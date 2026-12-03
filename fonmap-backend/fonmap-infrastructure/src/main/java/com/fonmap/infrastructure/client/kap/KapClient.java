package com.fonmap.infrastructure.client.kap;

import com.fonmap.infrastructure.client.kap.dto.KapDisclosureMetadata;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.parser.util.PdfParsingUtils;
import io.netty.channel.ChannelOption;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * KAP Portföy Dağılım Raporu PDF belgelerini resmi bildirim API'si, web araması veya yerel örnekler üzerinden temin eder.
 * İndirilen belgelerin {@code %PDF-} başlığını doğrular ve tekrar işlenmeyi önlemek için SHA-256 özetini hesaplar.
 */
@Component
@Slf4j
public class KapClient {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final Duration OID_CACHE_TTL = Duration.ofHours(24);
    private static final Pattern SUMMARY_YM_PATTERN = Pattern.compile("(?<!\\d)(20\\d{2})[/.-](0?[1-9]|1[0-2])(?!\\d)");
    private static final Pattern SUMMARY_MY_PATTERN = Pattern.compile("(?<!\\d)(0?[1-9]|1[0-2])[/.-](20\\d{2})(?!\\d)");
    private static final Pattern HHMMSS_PATTERN = Pattern.compile("(\\d{2}:\\d{2}(?::\\d{2})?)");
    private static final Pattern EXCLUDED_DISCLOSURE_PATTERN = Pattern.compile(
            "toplam gider|gider bilgileri|komisyon|izahname|bilgilendirme formu|genel aciklama|pay alim satim");

    private record CachedOid(String oid, Instant expiresAt) {}

    private final WebClient webClient;
    private final java.net.http.HttpClient jdkHttpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock clock;
    private final ConcurrentHashMap<String, CachedOid> fundOidCache = new ConcurrentHashMap<>();

    public KapClient() {
        this(Clock.system(ISTANBUL_ZONE));
    }

    @Autowired
    public KapClient(Clock clock) {
        this.clock = clock != null ? clock : Clock.system(ISTANBUL_ZONE);

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10_000)
                .responseTimeout(Duration.ofSeconds(45))
                .followRedirect(false);

        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(25 * 1024 * 1024))
                .build();

        this.webClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .build();

        this.jdkHttpClient = java.net.http.HttpClient.newBuilder()
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @PreDestroy
    public void shutdown() {
        jdkHttpClient.close();
    }

    public KapPdfDto fetchPdf(String fundCode, String pdfUrl) {
        return fetchPdf(fundCode, null, pdfUrl);
    }

    public KapPdfDto fetchPdf(String fundCode, String managerName, String pdfUrl) {
        return fetchPdf(fundCode, managerName, pdfUrl, null);
    }

    /**
     * Doğrudan PDF URL'si verilmişse onu indirir; aksi halde KAP bildirimlerini tarayarak
     * hedef fonun en güncel Portföy Dağılım Raporu PDF'ini otomatik keşfeder.
     */
    public KapPdfDto fetchPdf(String fundCode, String managerName, String pdfUrl, String fundTitle) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            throw new IllegalArgumentException("[KapClient] Fon kodu boş olamaz!");
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);

        if (pdfUrl != null && !pdfUrl.trim().isEmpty()) {
            try {
                log.info("[KapClient] Doğrudan URL indirmesi başlatılıyor: Fon='{}', URL='{}'", normalizedCode, pdfUrl);
                return downloadFromUrl(normalizedCode, pdfUrl.trim());
            } catch (Exception e) {
                log.warn("[KapClient] Doğrudan URL indirmesi başarısız oldu ({}).", e.getMessage());
            }
        }

        if (pdfUrl == null || pdfUrl.trim().isEmpty()) {
            try {
                log.info("[KapClient] 🔍 Otomatik KAP canlı keşfi başlatılıyor: Fon='{}', Yönetici='{}', Unvan='{}'...",
                        normalizedCode, managerName, fundTitle);
                KapPdfDto discoveredDto = discoverAndDownloadLatestPdf(normalizedCode, managerName, fundTitle);
                if (discoveredDto != null && !discoveredDto.isEmpty()) {
                    log.info("[KapClient] 🎯 Otomatik keşif BAŞARILI: Fon='{}', Dosya='{}', Boyut={} KB",
                            normalizedCode, discoveredDto.getFileName(), String.format("%.2f", discoveredDto.getSizeInKb()));
                    return discoveredDto;
                }
            } catch (Exception e) {
                log.warn("[KapClient] Otomatik KAP keşfi başarısız/sonuçsuz: Fon='{}' -> {}", normalizedCode, e.getMessage());
            }
        }

        throw new IllegalStateException(String.format(
                "KAP'ta '%s' fonu için yayınlanmış güncel bir portföy dağılım raporu bulunamadı. Lütfen yönetim panelindeki 'PDF Yükle' butonu ile fonun aylık dağılım PDF'ini doğrudan sisteme aktarınız.",
                normalizedCode));
    }

    public KapPdfDto discoverAndDownloadLatestPdf(String fundCode) {
        return discoverAndDownloadLatestPdf(fundCode, null);
    }

    public KapPdfDto discoverAndDownloadLatestPdf(String fundCode, String managerName) {
        return discoverAndDownloadLatestPdf(fundCode, managerName, null);
    }

    /**
     * KAP YF/BYF fon katalog sayfalarından hedef fonun tekil MKK fundOid kimliğini çözümler (24 saat önbellekli).
     */
    public String findSingleFundOid(String fundCode) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            return null;
        }
        String cleanCode = fundCode.trim().toUpperCase(Locale.ROOT);
        Instant now = Instant.now(clock);
        CachedOid cached = fundOidCache.get(cleanCode);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.oid();
        }

        String oid = scanPageForSingleFundOid("https://www.kap.org.tr/tr/YatirimFonlari/YF", cleanCode);
        if (oid == null) {
            oid = scanPageForSingleFundOid("https://www.kap.org.tr/tr/YatirimFonlari/BYF", cleanCode);
        }
        if (oid != null) {
            fundOidCache.put(cleanCode, new CachedOid(oid, now.plus(OID_CACHE_TTL)));
        }
        return oid;
    }

    private String scanPageForSingleFundOid(String pageUrl, String targetFundCode) {
        try {
            String pageHtml = webClient.get()
                    .uri(pageUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            if (pageHtml == null || pageHtml.isEmpty()) return null;

            Pattern re = Pattern.compile(
                    "\\\\?\"fundOid\\\\?\":\\s*\\\\?\"([A-Fa-f0-9]+)\\\\?\"[^{}]*?\\\\?\"fundCode\\\\?\":\\s*\\\\?\""
                            + Pattern.quote(targetFundCode) + "\\\\?\"");
            Matcher m = re.matcher(pageHtml);
            if (m.find()) {
                String fundOid = m.group(1);
                log.info("[KapClient] 🎯 KAP'tan tekil fon kimliği (fundOid) anında çözümlendi: Fon='{}' -> {}", targetFundCode, fundOid);
                return fundOid;
            }
        } catch (Exception e) {
            log.warn("[KapClient] '{}' üzerinden fon kimliği sorgulanırken hata: {}", pageUrl, e.getMessage());
        }
        return null;
    }

    /**
     * KAP Resmi REST API'sini (byCriteria) sorgulayarak hedef fonun en son
     * "Portföy Dağılım Raporu" bildirim üst verisini döner.
     */
    public Optional<KapDisclosureMetadata> discoverLatestDisclosureMetadataViaOfficialApi(String fundCode) {
        String fundOid = findSingleFundOid(fundCode);
        if (fundOid == null) {
            log.warn("[KapClient] Fon '{}' için KAP resmi fundOid kimliği çözümlenemedi.", fundCode);
            return Optional.empty();
        }

        try {
            LocalDate today = LocalDate.now(clock);
            LocalDate fromDate = today.minusDays(120);

            String postBody = String.format("""
                {
                  "fromDate": "%s",
                  "toDate": "%s",
                  "fundTypeList": ["YF", "BYF", "EYF"],
                  "fundOidList": ["%s"],
                  "mkkMemberOidList": [],
                  "passiveFundOidList": [],
                  "disclosureClass": "",
                  "isLate": "",
                  "subjectList": [],
                  "discIndex": [],
                  "fromSrc": false,
                  "srcCategory": ""
                }
                """, fromDate, today, fundOid);

            String responseJson = webClient.post()
                    .uri("https://www.kap.org.tr/tr/api/disclosure/funds/byCriteria")
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Accept-Language", "tr-TR,tr;q=0.9")
                    .bodyValue(postBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            Optional<KapDisclosureMetadata> selected = selectLatestPortfolioDisclosure(responseJson, clock);
            selected.ifPresent(meta -> log.info(
                    "[KapClient] 🚀 KAP Resmi API'sinden en güncel Portföy Dağılım Raporu seçildi: Fon='{}', Bildirim ID={}, YayınTarihi={}, Dönem={}, Özet='{}'",
                    fundCode, meta.disclosureId(), meta.publishDate(), meta.derivedPeriodDate(), meta.summary()));
            return selected;
        } catch (Exception e) {
            log.warn("[KapClient] KAP resmi byCriteria API sorgusu başarısız: Fon='{}' -> {}", fundCode, e.getMessage());
            return Optional.empty();
        }
    }

    public String discoverLatestDisclosureViaOfficialApi(String fundCode) {
        return discoverLatestDisclosureMetadataViaOfficialApi(fundCode)
                .map(KapDisclosureMetadata::disclosureId)
                .orElse(null);
    }

    Optional<KapDisclosureMetadata> selectLatestPortfolioDisclosure(String responseJson, Clock referenceClock) {
        if (responseJson == null || responseJson.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode rootNode = objectMapper.readTree(responseJson);
            if (!rootNode.isArray()) {
                return Optional.empty();
            }

            Clock activeClock = referenceClock != null ? referenceClock : clock;
            List<KapDisclosureMetadata> candidates = new ArrayList<>();
            for (JsonNode item : rootNode) {
                String subject = item.path("subject").asText("");
                String summary = item.path("summary").asText("");
                String normSub = normalizeTurkish(subject + " " + summary);

                if (!normSub.contains("portfoy dagilim")) {
                    continue;
                }
                if (EXCLUDED_DISCLOSURE_PATTERN.matcher(normSub).find()) {
                    continue;
                }

                long disclosureIndex = item.path("disclosureIndex").asLong(0);
                if (disclosureIndex <= 0) {
                    continue;
                }

                String publishDateStr = item.path("publishDate").asText("");
                String year = item.path("year").asText("");
                String period = item.path("period").asText("");

                LocalDateTime publishDate = parseKapPublishDate(publishDateStr, activeClock);
                LocalDate derivedPeriodDate = derivePeriodEndDate(year, period, summary);

                candidates.add(new KapDisclosureMetadata(
                        String.valueOf(disclosureIndex),
                        disclosureIndex,
                        publishDate,
                        derivedPeriodDate,
                        year,
                        period,
                        summary
                ));
            }

            return candidates.stream().max(
                    Comparator.comparing(KapDisclosureMetadata::publishDate, Comparator.nullsFirst(Comparator.naturalOrder()))
                            .thenComparingLong(KapDisclosureMetadata::disclosureIndex)
            );
        } catch (Exception e) {
            log.warn("[KapClient] KAP byCriteria JSON ayrıştırma hatası: {}", e.getMessage());
            return Optional.empty();
        }
    }

    static LocalDateTime parseKapPublishDate(String raw, Clock referenceClock) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        Clock activeClock = referenceClock != null ? referenceClock : Clock.system(ISTANBUL_ZONE);
        String ascii = PdfParsingUtils.normalizeTurkishAscii(trimmed);

        if (ascii.startsWith("BUGUN") || ascii.startsWith("DUN")) {
            Matcher timeMatcher = HHMMSS_PATTERN.matcher(ascii);
            if (timeMatcher.find()) {
                String timePart = timeMatcher.group(1);
                LocalTime time = LocalTime.parse(timePart.length() == 5 ? timePart + ":00" : timePart);
                LocalDate baseDate = ascii.startsWith("DUN")
                        ? LocalDate.now(activeClock).minusDays(1)
                        : LocalDate.now(activeClock);
                return baseDate.atTime(time);
            }
        }

        try {
            return java.time.OffsetDateTime.parse(trimmed)
                    .atZoneSameInstant(ISTANBUL_ZONE)
                    .toLocalDateTime();
        } catch (Exception ignored) {
        }

        List<DateTimeFormatter> dtFormatters = List.of(
                DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss"),
                DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"),
                DateTimeFormatter.ofPattern("dd.MM.yy HH:mm:ss"),
                DateTimeFormatter.ofPattern("dd.MM.yy HH:mm"),
                DateTimeFormatter.ofPattern("d.M.yyyy HH:mm:ss"),
                DateTimeFormatter.ofPattern("d.M.yyyy HH:mm"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        );
        for (DateTimeFormatter fmt : dtFormatters) {
            try {
                return LocalDateTime.parse(trimmed, fmt);
            } catch (Exception ignored) {
            }
        }

        for (DateTimeFormatter dFmt : List.of(
                DateTimeFormatter.ofPattern("dd.MM.yyyy"),
                DateTimeFormatter.ofPattern("dd.MM.yy"),
                DateTimeFormatter.ofPattern("d.M.yyyy"),
                DateTimeFormatter.ISO_LOCAL_DATE)) {
            try {
                return LocalDate.parse(trimmed, dFmt).atStartOfDay();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static LocalDate derivePeriodEndDate(String year, String period, String summary) {
        if (summary != null && !summary.isBlank()) {
            LocalDate fromMonthWord = PdfParsingUtils.parseMonthYear(summary);
            if (fromMonthWord != null) {
                return fromMonthWord;
            }
            Matcher ymMatcher = SUMMARY_YM_PATTERN.matcher(summary);
            LocalDate lastYm = null;
            while (ymMatcher.find()) {
                int y = Integer.parseInt(ymMatcher.group(1));
                int m = Integer.parseInt(ymMatcher.group(2));
                lastYm = YearMonth.of(y, m).atEndOfMonth();
            }
            if (lastYm != null) {
                return lastYm;
            }
            Matcher myMatcher = SUMMARY_MY_PATTERN.matcher(summary);
            LocalDate lastMy = null;
            while (myMatcher.find()) {
                int m = Integer.parseInt(myMatcher.group(1));
                int y = Integer.parseInt(myMatcher.group(2));
                lastMy = YearMonth.of(y, m).atEndOfMonth();
            }
            if (lastMy != null) {
                return lastMy;
            }
        }

        if (year != null && year.trim().matches("20\\d{2}") && period != null && !period.isBlank()) {
            int y = Integer.parseInt(year.trim());
            String cleanPeriod = period.trim();
            LocalDate fromPeriodName = PdfParsingUtils.parseMonthYear(cleanPeriod + " " + y);
            if (fromPeriodName != null) {
                return fromPeriodName;
            }
            if (cleanPeriod.matches("0?[1-9]|1[0-2]")) {
                return YearMonth.of(y, Integer.parseInt(cleanPeriod)).atEndOfMonth();
            }
        }
        return null;
    }

    public KapPdfDto discoverAndDownloadLatestPdf(String fundCode, String managerName, String fundTitle) {
        try {
            Optional<KapDisclosureMetadata> metaOpt = discoverLatestDisclosureMetadataViaOfficialApi(fundCode);
            String disclosureId = metaOpt.map(KapDisclosureMetadata::disclosureId).orElse(null);

            if (disclosureId == null) {
                log.info("[KapClient] Fon '{}' resmi API'de bulunamadı, HTML arama rotaları taranıyor...", fundCode);
                String searchUrl = "https://www.kap.org.tr/tr/bildirim-sorgu-sonuc?srcbar=Y&cmp=N&cat=2&kw="
                        + fundCode + "&slf=ALL";
                String searchHtml = webClient.get()
                        .uri(searchUrl)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .retrieve()
                        .bodyToMono(String.class)
                        .block(Duration.ofSeconds(10));

                if (searchHtml != null && !searchHtml.isEmpty()) {
                    disclosureId = extractLatestDisclosureId(searchHtml, fundCode, managerName, fundTitle);
                }
                if (disclosureId == null) {
                    disclosureId = discoverFromSearchRoute(fundCode, managerName, fundTitle);
                }
            }

            if (disclosureId == null) {
                log.warn("[KapClient] Fon '{}' (Yönetici: '{}', Unvan: '{}') için KAP'ta henüz eşleşen 'Portföy Dağılım Raporu' bildirimi bulunamadı.",
                        fundCode, managerName, fundTitle);
                return null;
            }

            log.info("[KapClient] 📌 Fon '{}' için en güncel bildirim ID tespit edildi: {}", fundCode, disclosureId);

            String disclosureDetailUrl = "https://www.kap.org.tr/tr/Bildirim/" + disclosureId;
            String detailHtml = webClient.get()
                    .uri(disclosureDetailUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            String pdfDownloadUrl = extractPdfDownloadUrl(detailHtml, disclosureId);
            if (pdfDownloadUrl == null) {
                log.warn("[KapClient] Bildirim '{}' içinde PDF indirme linki bulunamadı.", disclosureId);
                return null;
            }

            byte[] bytes = downloadPdfBytes(pdfDownloadUrl);

            if (bytes == null || bytes.length == 0) {
                throw new IllegalStateException("İndirilen PDF dosyası boş: " + pdfDownloadUrl);
            }

            String sha256 = calculateSha256(bytes);
            String fileName = extractFileNameFromUrl(pdfDownloadUrl, fundCode);

            return KapPdfDto.builder()
                    .fundCode(fundCode)
                    .fileName(fileName)
                    .content(bytes)
                    .sha256Hash(sha256)
                    .source("KAP_AUTOMATED")
                    .pdfUrl(pdfDownloadUrl)
                    .disclosureId(disclosureId)
                    .publishDate(metaOpt.map(KapDisclosureMetadata::publishDate).orElse(null))
                    .disclosurePeriodDate(metaOpt.map(KapDisclosureMetadata::derivedPeriodDate).orElse(null))
                    .downloadedAt(LocalDateTime.now(clock))
                    .build();

        } catch (Exception e) {
            log.error("[KapClient] Otomatik keşif sırasında hata oluştu: Fon='{}' -> {}", fundCode, e.getMessage());
            return null;
        }
    }

    private String normalizeTurkish(String text) {
        if (text == null) return "";
        String lower = text.toLowerCase(Locale.ROOT)
                .replace('ı', 'i')
                .replace('İ', 'i');
        return java.text.Normalizer.normalize(lower, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }

    List<String> extractDistinctKeywords(String title, String manager) {
        if (title == null || title.trim().isEmpty()) {
            return List.of();
        }
        String normalizedTitle = normalizeTurkish(title);
        String[] words = normalizedTitle.replaceAll("[^a-z0-9]", " ").split("\\s+");
        Set<String> stopWords = new HashSet<>(Set.of(
                "fonu", "fon", "hisse", "senedi", "sened", "tl", "portfoy", "yonetimi", "yonetim",
                "a", "s", "as", "ve", "ile", "icin", "veya", "yogun", "serbest", "degisken", "semsiye"
        ));
        if (manager != null && !manager.trim().isEmpty()) {
            String normalizedMgr = normalizeTurkish(manager);
            String[] mgrWords = normalizedMgr.replaceAll("[^a-z0-9]", " ").split("\\s+");
            for (String mw : mgrWords) {
                if (!mw.isEmpty()) {
                    stopWords.add(mw);
                }
            }
        }
        List<String> keywords = new ArrayList<>();
        for (String w : words) {
            if (w.length() >= 2 && !stopWords.contains(w)) {
                keywords.add(w);
            }
        }
        return keywords;
    }

    String discoverFromSearchRoute(String fundCode, String managerName) {
        return discoverFromSearchRoute(fundCode, managerName, null);
    }

    /**
     * KAP genel arama listesinde sonuç bulunamadığında {@code /tr/search/{code}/1..5} sayfalarını tarar;
     * konu, yönetici şirket ve fon kodu/unvan anahtar kelimeleriyle çapraz doğrulama yapar.
     */
    String discoverFromSearchRoute(String fundCode, String managerName, String fundTitle) {
        String code = fundCode.trim().toUpperCase(Locale.ROOT);
        String mgr = managerName != null ? managerName.trim() : "";
        List<String> keywords = extractDistinctKeywords(fundTitle, managerName);

        for (int page = 1; page <= 5; page++) {
            try {
                String searchPageUrl = "https://www.kap.org.tr/tr/search/" + code + "/" + page;
                String html = webClient.get()
                        .uri(searchPageUrl)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7")
                        .retrieve()
                        .bodyToMono(String.class)
                        .block(Duration.ofSeconds(10));

                if (html == null || html.isEmpty()) {
                    continue;
                }

                java.util.regex.Pattern re = java.util.regex.Pattern.compile("/tr/Bildirim/(\\d+)");
                java.util.regex.Matcher m = re.matcher(html);
                while (m.find()) {
                    String id = m.group(1);
                    int start = Math.max(0, m.start() - 50);
                    int end = Math.min(html.length(), m.start() + 400);
                    String snippet = normalizeTurkish(html.substring(start, end));

                    if (!snippet.contains("portfoy dagilim")) {
                        continue;
                    }

                    if (snippet.contains("toplam gider") || snippet.contains("gider bilgileri")
                            || snippet.contains("bilgilendirme formu") || snippet.contains("genel aciklama")
                            || snippet.contains("izahname") || snippet.contains("pay alim satim")
                            || snippet.contains("komisyon")) {
                        continue;
                    }

                    boolean mgrMatch = true;
                    if (!mgr.isEmpty()) {
                        String cleanMgr = normalizeTurkish(mgr.replaceAll("(?i)(yönetimi|yonetimi|a\\.ş\\.|a\\.s\\.|as|aş|şirketi|sirketi)", "").trim());
                        mgrMatch = cleanMgr.isEmpty() || snippet.contains(cleanMgr);
                    }
                    if (!mgrMatch) {
                        continue;
                    }

                    boolean fundMatch = false;

                    String plainSnippet = snippet.replaceAll("<[^>]+>", " ").toUpperCase(Locale.ROOT);
                    if (containsCodeWordBoundary(plainSnippet, code)) {
                        fundMatch = true;
                    }

                    if (!fundMatch && !keywords.isEmpty()) {
                        long matchedCount = keywords.stream().filter(snippet::contains).count();
                        if (keywords.size() <= 2 && matchedCount >= 1) {
                            fundMatch = true;
                        } else if (keywords.size() > 2 && (matchedCount >= 2 || matchedCount * 2 >= keywords.size())) {
                            fundMatch = true;
                        }
                    }

                    if (!fundMatch && (fundTitle == null || fundTitle.trim().isEmpty()) && page == 1) {
                        fundMatch = true;
                    }

                    if (fundMatch) {
                        log.info("[KapClient] 🎯 KAP metin aramasından (/tr/search/{}/{}) en güncel bildirim ID bulundu: {}", code, page, id);
                        return id;
                    }
                }
            } catch (Exception e) {
                log.warn("[KapClient] Metin arama sayfası ({}) taranırken hata: {}", page, e.getMessage());
            }
        }
        return null;
    }

    String extractLatestDisclosureId(String html) {
        return extractLatestDisclosureId(html, null, null);
    }

    String extractLatestDisclosureId(String html, String fundCode, String managerName) {
        return extractLatestDisclosureId(html, fundCode, managerName, null);
    }

    /**
     * KAP HTML bildirim tablosundan hedef fon ve yöneticiyle eşleşen en güncel Portföy Dağılım Raporu ID'sini ayıklar.
     */
    String extractLatestDisclosureId(String html, String fundCode, String managerName, String fundTitle) {
        if (html == null) return null;

        String code = fundCode != null ? fundCode.trim().toUpperCase(java.util.Locale.ROOT) : "";
        String mgr = managerName != null ? managerName.trim().toUpperCase(java.util.Locale.ROOT) : "";

        java.util.regex.Pattern trPattern = java.util.regex.Pattern.compile(
                "(?i)<tr[^>]*id=\"notification\\d+\"[^>]*>(.*?)</tr>", java.util.regex.Pattern.DOTALL);
        java.util.regex.Matcher trMatcher = trPattern.matcher(html);

        while (trMatcher.find()) {
            String rowHtml = trMatcher.group(1);
            String rowLower = rowHtml.toLowerCase(java.util.Locale.ROOT);

            boolean isPdr = rowLower.contains("portföy dağılım") || rowLower.contains("portfoy dagilim");
            if (!isPdr) {
                continue;
            }

            if (rowLower.contains("toplam gider") || rowLower.contains("gider bilgileri")
                    || rowLower.contains("bilgilendirme formu") || rowLower.contains("genel açıklama")
                    || rowLower.contains("izahname")) {
                continue;
            }

            String rowPlainUpper = rowHtml.replaceAll("<[^>]+>", " ").toUpperCase(java.util.Locale.ROOT);
            boolean hasCodeToken = !code.isEmpty() && containsCodeWordBoundary(rowPlainUpper, code);

            boolean matchesManager = true;
            if (!mgr.isEmpty()) {
                String cleanMgr = normalizeTurkish(mgr.replaceAll("(?i)(yönetimi|yonetimi|a\\.ş\\.|a\\.s\\.|as|aş|şirketi|sirketi|portföy|portfoy)", "").trim());
                String normRow = normalizeTurkish(rowPlainUpper);
                matchesManager = cleanMgr.isEmpty() || normRow.contains(cleanMgr);
            }

            if (!matchesManager && hasCodeToken) {
                matchesManager = true;
            }

            if (!matchesManager) {
                continue;
            }

            boolean matchesFund = hasCodeToken;

            if (!matchesFund && fundTitle != null && !fundTitle.trim().isEmpty()) {
                List<String> keywords = extractDistinctKeywords(fundTitle, managerName);
                String normalizedRow = normalizeTurkish(rowHtml);
                long matched = keywords.stream().filter(normalizedRow::contains).count();
                if (keywords.size() <= 2 && matched >= 1) {
                    matchesFund = true;
                } else if (keywords.size() > 2 && (matched >= 2 || matched * 2 >= keywords.size())) {
                    matchesFund = true;
                }
            } else if (!matchesFund && (fundTitle == null || fundTitle.trim().isEmpty())) {
                matchesFund = code.isEmpty();
            }

            if (!matchesFund) {
                continue;
            }

            java.util.regex.Pattern idPattern = java.util.regex.Pattern.compile("id=\"(\\d+)\"[^>]*name=\"notification-checkbox\"");
            java.util.regex.Matcher idMatcher = idPattern.matcher(rowHtml);
            if (idMatcher.find()) {
                return idMatcher.group(1);
            }

            java.util.regex.Pattern idPattern2 = java.util.regex.Pattern.compile("name=\"notification-checkbox\"[^>]*id=\"(\\d+)\"");
            java.util.regex.Matcher idMatcher2 = idPattern2.matcher(rowHtml);
            if (idMatcher2.find()) {
                return idMatcher2.group(1);
            }
        }
        return null;
    }

    String extractPdfDownloadUrl(String disclosureHtml, String disclosureId) {
        if (disclosureHtml == null) return null;

        java.util.regex.Pattern fullPattern = java.util.regex.Pattern.compile(
                "href=\"(https://www\\.kap\\.org\\.tr/tr/api/file/download/[a-zA-Z0-9]+)\"");
        java.util.regex.Matcher fullMatcher = fullPattern.matcher(disclosureHtml);
        if (fullMatcher.find()) {
            return fullMatcher.group(1);
        }

        java.util.regex.Pattern relPattern = java.util.regex.Pattern.compile(
                "href=\"(/tr/api/file/download/[a-zA-Z0-9]+)\"");
        java.util.regex.Matcher relMatcher = relPattern.matcher(disclosureHtml);
        if (relMatcher.find()) {
            return "https://www.kap.org.tr" + relMatcher.group(1);
        }

        return "https://www.kap.org.tr/tr/api/BildirimPdf/" + disclosureId;
    }

    public KapPdfDto downloadFromUrl(String fundCode, String pdfUrl) {
        try {
            byte[] bytes = downloadPdfBytes(pdfUrl);

            if (bytes == null || bytes.length == 0) {
                throw new IllegalStateException("KAP sunucusundan boş PDF yanıtı döndü: " + pdfUrl);
            }

            String sha256 = calculateSha256(bytes);
            String fileName = extractFileNameFromUrl(pdfUrl, fundCode);

            log.info("[KapClient] Canlı PDF başarıyla indirildi: Fon='{}', Boyut={} KB, SHA256={}",
                    fundCode, String.format("%.2f", bytes.length / 1024.0), sha256);

            return KapPdfDto.builder()
                    .fundCode(fundCode)
                    .fileName(fileName)
                    .content(bytes)
                    .sha256Hash(sha256)
                    .source("KAP_ONLINE")
                    .pdfUrl(pdfUrl)
                    .downloadedAt(LocalDateTime.now(clock))
                    .build();

        } catch (Exception e) {
            log.error("[KapClient] PDF indirme hatası: URL='{}' -> {}", pdfUrl, e.getMessage());
            throw new RuntimeException("KAP PDF indirilemedi: " + e.getMessage(), e);
        }
    }

    private static boolean containsCodeWordBoundary(String plainUpperText, String code) {
        if (plainUpperText == null || plainUpperText.isEmpty() || code == null || code.isEmpty()) {
            return false;
        }
        return Pattern.compile("(?<![A-Z0-9])" + Pattern.quote(code) + "(?![A-Z0-9])")
                .matcher(plainUpperText)
                .find();
    }

    static URI validateAllowedKapUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("KAP PDF URL bos olamaz.");
        }
        URI uri = URI.create(rawUrl.trim());
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        if (!"https".equalsIgnoreCase(scheme)
                || host == null
                || uri.getUserInfo() != null
                || (port != -1 && port != 443)) {
            throw new IllegalArgumentException("Yalnizca guvenli https://kap.org.tr adresleri kabul edilir.");
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (!"kap.org.tr".equals(normalizedHost) && !"www.kap.org.tr".equals(normalizedHost)) {
            throw new IllegalArgumentException("Izin verilmeyen KAP host adresi: " + normalizedHost);
        }
        return uri;
    }

    static boolean isValidPdf(byte[] bytes) {
        if (bytes == null || bytes.length < 5) {
            return false;
        }
        int prefixLen = Math.min(bytes.length, 1024);
        String header = new String(bytes, 0, prefixLen, StandardCharsets.ISO_8859_1);
        return header.contains("%PDF-");
    }

    private byte[] downloadPdfBytes(String pdfDownloadUrl) {
        final int maxPdfBytes = 25 * 1024 * 1024;
        final int maxRedirects = 3;
        URI currentUri = validateAllowedKapUri(pdfDownloadUrl);
        log.info("[KapClient] 📥 Ek PDF indirme linki yakalandı: {}", currentUri);
        try {
            for (int hop = 0; hop <= maxRedirects; hop++) {
                java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                        .uri(currentUri)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                        .header("Accept", "application/pdf,application/octet-stream,*/*")
                        .header("Accept-Language", "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7")
                        .timeout(Duration.ofSeconds(60))
                        .GET()
                        .build();

                java.net.http.HttpResponse<InputStream> response = jdkHttpClient.send(
                        request, java.net.http.HttpResponse.BodyHandlers.ofInputStream());

                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    try (InputStream ignored = response.body()) {
                        String location = response.headers().firstValue("Location").orElse(null);
                        if (location == null || location.isBlank() || hop == maxRedirects) {
                            throw new IllegalStateException("KAP yonlendirme limiti asildi veya Location bos: " + status);
                        }
                        URI resolved = currentUri.resolve(location.trim());
                        currentUri = validateAllowedKapUri(resolved.toString());
                        continue;
                    }
                }

                if (status >= 200 && status < 300) {
                    byte[] body = readBoundedBytes(response.body(), maxPdfBytes);
                    if (isValidPdf(body)) {
                        log.info("[KapClient] PDF yerel java.net.http ile başarıyla indirildi. Boyut={} KB", String.format("%.2f", body.length / 1024.0));
                        return body;
                    }
                    log.warn("[KapClient] java.net.http geçersiz PDF içeriği döndürdü (boyut={}). WebClient deneniyor...",
                            body != null ? body.length : 0);
                } else {
                    try (InputStream ignored = response.body()) {
                        log.warn("[KapClient] java.net.http ile indirme durumu {}. WebClient deneniyor...", status);
                    }
                }
                break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("KAP PDF indirme kesintiye ugradi.", e);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[KapClient] java.net.http ile indirme başarısız ({}), WebClient ile devam ediliyor...", e.getMessage());
        }

        byte[] webClientBytes = webClient.get()
                .uri(currentUri)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Accept", "application/pdf,application/octet-stream,*/*")
                .retrieve()
                .bodyToMono(byte[].class)
                .block(Duration.ofSeconds(45));

        if (!isValidPdf(webClientBytes)) {
            throw new IllegalStateException("KAP sunucusundan geçerli bir PDF alınamadı (HTML veya hata yanıtı): " + currentUri);
        }
        return webClientBytes;
    }

    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        try (InputStream input = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalStateException("Indirilen PDF maksimum boyut sinirini asti (" + maxBytes + " byte).");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    public KapPdfDto loadFromLocalSample(String fundCode) {
        try {
            Path samplesDir = findSamplesDirectory();
            Path pdfPath = findSamplePdfFile(samplesDir, fundCode);

            byte[] bytes = Files.readAllBytes(pdfPath);
            if (bytes.length == 0) {
                throw new IllegalStateException("Örnek PDF dosyası boş: " + pdfPath);
            }

            String sha256 = calculateSha256(bytes);
            String fileName = pdfPath.getFileName().toString();

            log.info("[KapClient] Yerel örnek PDF başarıyla yüklendi: Dosya='{}', Boyut={} KB, SHA256={}",
                    fileName, String.format("%.2f", bytes.length / 1024.0), sha256);

            return KapPdfDto.builder()
                    .fundCode(fundCode)
                    .fileName(fileName)
                    .content(bytes)
                    .sha256Hash(sha256)
                    .source("LOCAL_SAMPLE")
                    .downloadedAt(LocalDateTime.now(clock))
                    .build();

        } catch (Exception e) {
            log.error("[KapClient] Yerel örnek PDF okunamadı: Fon='{}' -> {}", fundCode, e.getMessage());
            throw new RuntimeException("Yerel PDF okunamadı: " + e.getMessage(), e);
        }
    }

    public String calculateSha256(byte[] data) {
        if (data == null) {
            data = new byte[0];
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(data);

            StringBuilder hexString = new StringBuilder(64);
            for (byte b : hashBytes) {
                hexString.append(String.format("%02x", b));
            }
            return hexString.toString();

        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algoritması JVM'de bulunamadı!", e);
        }
    }

    public boolean hasLocalSamples() {
        try {
            findSamplesDirectory();
            return true;
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    public boolean hasSamplePdfForFund(String fundCode) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            return false;
        }
        return !findAllSamplePdfFiles(fundCode.trim()).isEmpty();
    }

    public Path findSamplesDirectory() throws FileNotFoundException {
        List<Path> candidatePaths = new ArrayList<>();
        candidatePaths.add(Paths.get("samples"));
        candidatePaths.add(Paths.get("../samples"));
        candidatePaths.add(Paths.get("../../samples"));

        String userDir = System.getProperty("user.dir", ".");
        Path current = Paths.get(userDir);
        candidatePaths.add(current.resolve("samples"));
        candidatePaths.add(current.resolve("../samples").normalize());
        candidatePaths.add(current.resolve("../../samples").normalize());

        for (Path p : candidatePaths) {
            if (Files.exists(p) && Files.isDirectory(p)) {
                return p.toAbsolutePath().normalize();
            }
        }

        throw new FileNotFoundException("Projede 'samples' örnek PDF klasörü bulunamadı! Taranan yollar: " + candidatePaths);
    }

    public List<Path> findAllSamplePdfFiles(String fundCode) {
        try {
            Path samplesDir = findSamplesDirectory();
            String code = fundCode.toUpperCase(Locale.ROOT);
            String prefixUnder = code + "_";
            String prefixDot = code + ".";
            String prefixDash = code + "-";

            List<Path> matchingFiles = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(samplesDir, "*.pdf")) {
                for (Path entry : stream) {
                    String fileName = entry.getFileName().toString().toUpperCase(Locale.ROOT);
                    if (fileName.startsWith(prefixUnder) || fileName.startsWith(prefixDot) || fileName.startsWith(prefixDash)) {
                        matchingFiles.add(entry);
                    }
                }
            }
            matchingFiles.sort((a, b) -> b.getFileName().toString().compareToIgnoreCase(a.getFileName().toString()));
            return matchingFiles;
        } catch (Exception e) {
            log.warn("[KapClient] Örnek PDF dosyaları listelenemedi: Fon='{}', Hata={}", fundCode, e.getMessage());
            return List.of();
        }
    }

    public KapPdfDto loadSpecificSampleFile(String fundCode, String fileName) {
        try {
            Path samplesDir = findSamplesDirectory();
            Path targetFile = samplesDir.resolve(fileName).normalize();
            if (!targetFile.startsWith(samplesDir)) {
                throw new SecurityException("Yetkisiz dosya erişimi veya geçersiz dosya yolu: " + fileName);
            }
            if (!Files.exists(targetFile) || !Files.isRegularFile(targetFile)) {
                throw new FileNotFoundException("Belirtilen dosya bulunamadı: " + fileName);
            }

            byte[] bytes = Files.readAllBytes(targetFile);
            String sha256 = calculateSha256(bytes);
            return KapPdfDto.builder()
                    .fundCode(fundCode.toUpperCase(Locale.ROOT))
                    .fileName(targetFile.getFileName().toString())
                    .content(bytes)
                    .sha256Hash(sha256)
                    .source(targetFile.getFileName().toString())
                    .downloadedAt(LocalDateTime.now(clock))
                    .build();
        } catch (Exception e) {
            log.error("[KapClient] Spesifik örnek dosya okunamadı: Dosya='{}' -> {}", fileName, e.getMessage());
            throw new RuntimeException("Dosya okuma hatası: " + e.getMessage(), e);
        }
    }

    private Path findSamplePdfFile(Path samplesDir, String fundCode) throws FileNotFoundException {
        String code = fundCode.toUpperCase(Locale.ROOT);
        String prefixUnder = code + "_";
        String prefixDot = code + ".";
        String prefixDash = code + "-";

        List<Path> matchingFiles = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(samplesDir, "*.pdf")) {
            for (Path entry : stream) {
                String fileName = entry.getFileName().toString().toUpperCase(Locale.ROOT);
                if (fileName.startsWith(prefixUnder) || fileName.startsWith(prefixDot) || fileName.startsWith(prefixDash)) {
                    matchingFiles.add(entry);
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("'samples' dizini taranamadı: " + e.getMessage(), e);
        }

        if (!matchingFiles.isEmpty()) {
            matchingFiles.sort((a, b) -> b.getFileName().toString().compareToIgnoreCase(a.getFileName().toString()));
            return matchingFiles.get(0);
        }

        throw new FileNotFoundException("'samples/' klasöründe '" + code + "_*.pdf' formatında dosya bulunamadı!");
    }

    String extractFileNameFromUrl(String url, String fundCode) {
        try {
            int lastSlash = url.lastIndexOf('/');
            if (lastSlash != -1 && lastSlash < url.length() - 1) {
                String rawName = url.substring(lastSlash + 1);
                if (rawName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    return rawName;
                }
            }
        } catch (Exception ignored) {
        }
        return fundCode.toUpperCase(Locale.ROOT) + "_kap_raporu.pdf";
    }
}
