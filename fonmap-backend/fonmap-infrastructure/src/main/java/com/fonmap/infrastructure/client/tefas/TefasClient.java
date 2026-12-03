package com.fonmap.infrastructure.client.tefas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundProfileDto;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TEFAS resmi API uç noktalarından günlük kesinleşmiş fon birim pay fiyatlarını, tarihsel kapanış serilerini
 * ve fon künyelerini (unvan, kurucu, kategori) önbellek destekli olarak temin eden istemci.
 */
@Component
@Slf4j
public class TefasClient {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private static final String TEFAS_BASE_URL = "https://www.tefas.gov.tr";
    private static final String TEFAS_HISTORY_ENDPOINT = "/api/funds/fonFiyatBilgiGetir";
    private static final String TEFAS_LEGACY_ENDPOINT = "/api/DB/BindHistoryInfo";
    private static final String TEFAS_MODERN_ENDPOINT = "/api/funds/fonBilgiGetir";
    private static final DateTimeFormatter TEFAS_DATE_FORMATTER = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final List<String> MODERN_DATE_FIELDS = List.of("tarih", "TARIH", "sonTarih", "fiyatTarihi", "tarihSaat");
    private static final Pattern PORTFOY_PATTERN =
            Pattern.compile("^(.*?)\\s+PORTF[ÖO]Y\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final Duration INTRADAY_HISTORICAL_TTL = Duration.ofMinutes(5);
    private static final Duration SETTLED_HISTORICAL_TTL = Duration.ofHours(24);
    private static final int MAX_CACHE_ENTRIES = 1_000;
    private static final int MAX_HISTORICAL_CACHE_ENTRIES = 2_000;
    private static final int MAX_TEFAS_QUERY_DAYS = 90;

    private final WebClient webClient;
    private final ObjectMapper objectMapper;

    private record CacheEntry(TefasFundDto dto, Instant expiresAt) {
    }

    private record HistoricalCacheEntry(List<TefasFundDto> items, Instant expiresAt) {
        boolean isExpired(Instant now) {
            return now.isAfter(expiresAt);
        }
    }

    private final Map<String, CacheEntry> cache =
            Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    private final Map<String, HistoricalCacheEntry> historicalCache =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, HistoricalCacheEntry> eldest) {
                    return size() > MAX_HISTORICAL_CACHE_ENTRIES;
                }
            });

    public TefasClient() {
        this.objectMapper = new ObjectMapper();

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
                .responseTimeout(Duration.ofSeconds(15));

        ExchangeStrategies strategies = ExchangeStrategies.builder()
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(4 * 1024 * 1024))
                .build();

        this.webClient = WebClient.builder()
                .baseUrl(TEFAS_BASE_URL)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .defaultHeader("Origin", "https://www.tefas.gov.tr")
                .defaultHeader("Referer", "https://www.tefas.gov.tr/tr/fon-verileri")
                .defaultHeader("Accept", "application/json, text/plain, */*")
                .defaultHeader("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.8")
                .defaultHeader("X-Requested-With", "XMLHttpRequest")
                .build();
    }

    public TefasClient(WebClient webClient, ObjectMapper objectMapper) {
        this.webClient = webClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    /**
     * Belirli bir işlem günü için TEFAS resmi birim pay fiyatını döner; bugün için saat 23:00 öncesi henüz açıklanmadığından boş döner.
     */
    public Optional<TefasFundDto> fetchFundPrice(String fundCode, LocalDate date) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            throw new IllegalArgumentException("[TefasClient] Fon kodu boş olamaz!");
        }
        if (date == null) {
            throw new IllegalArgumentException("[TefasClient] Tarih boş olamaz!");
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        log.info("[TefasClient] TEFAS resmi fiyatı sorgulanıyor: Fon='{}', Hedef Tarih={}", normalizedCode, date);

        LocalDate todayIstanbul = LocalDate.now(ISTANBUL_ZONE);
        if (date.equals(todayIstanbul) && LocalDateTime.now(ISTANBUL_ZONE).getHour() < 23) {
            log.info("[TefasClient] Fon '{}' için {} tarihli resmi fiyat henüz TEFAS'ta yayımlanmamış.",
                    normalizedCode, date);
            return Optional.empty();
        }

        LocalDate currentTefasDate = determineCurrentTefasDate();
        if (date.equals(currentTefasDate)) {
            Optional<TefasFundDto> latest = fetchLatestFundPrice(normalizedCode);
            if (latest.isPresent() && date.equals(latest.get().getPriceDate())) {
                return latest;
            }
        }

        LocalDate queryStart = date.minusDays(15);
        List<TefasFundDto> results = fetchHistoricalPrices(normalizedCode, queryStart, date);
        if (results.isEmpty()) {
            log.info("[TefasClient] Fon '{}' için {} tarihli TEFAS kaydı bulunamadı.", normalizedCode, date);
            return Optional.empty();
        }

        return results.stream()
                .filter(r -> date.equals(r.getPriceDate()))
                .findFirst();
    }

    public Optional<TefasFundDto> fetchLatestFundPrice(String fundCode) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            return Optional.empty();
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);

        CacheEntry cached = cache.get(normalizedCode);
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) {
            log.trace("[TefasClient] Fon '{}' resmi fiyatı önbellekten sunuldu.", normalizedCode);
            return Optional.of(cached.dto());
        }

        try {
            Map<String, String> payload = Map.of("fonKodu", normalizedCode, "dil", "TR");
            String responseBody = webClient.post()
                    .uri(TEFAS_MODERN_ENDPOINT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            if (responseBody != null && !responseBody.isBlank()) {
                Optional<TefasFundDto> dtoOpt = parseModernTefasResponse(responseBody, normalizedCode);
                if (dtoOpt.isPresent()) {
                    TefasFundDto dto = dtoOpt.get();
                    cache.put(normalizedCode, new CacheEntry(dto, Instant.now().plus(CACHE_TTL)));
                    log.info("[TefasClient] TEFAS verisi alındı: Fon='{}', Tarih={}, Fiyat={} TL, Getiri=%{}",
                            normalizedCode, dto.getPriceDate(), dto.getUnitPrice(),
                            dto.getDailyReturn() != null ? dto.getDailyReturn().multiply(BigDecimal.valueOf(100))
                                    .setScale(4, RoundingMode.HALF_UP) : "-");
                    return Optional.of(dto);
                }
            }
        } catch (Exception e) {
            log.warn("[TefasClient] Modern TEFAS API hatası: Fon='{}' -> {}", normalizedCode, e.getMessage());
        }

        LocalDate today = LocalDate.now(ISTANBUL_ZONE);
        LocalDate queryStart = today.minusDays(15);
        List<TefasFundDto> results = fetchHistoricalPrices(normalizedCode, queryStart, today);
        if (!results.isEmpty()) {
            TefasFundDto dto = results.get(results.size() - 1);
            cache.put(normalizedCode, new CacheEntry(dto, Instant.now().plus(CACHE_TTL)));
            return Optional.of(dto);
        }

        return Optional.empty();
    }

    public Optional<TefasFundProfileDto> fetchFundProfile(String fundCode) {
        if (fundCode == null || fundCode.trim().isEmpty()) {
            return Optional.empty();
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);

        try {
            Map<String, String> payload = Map.of("fonKodu", normalizedCode, "dil", "TR");
            String responseBody = webClient.post()
                    .uri(TEFAS_MODERN_ENDPOINT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(10));

            if (responseBody != null && !responseBody.isBlank()) {
                JsonNode root = objectMapper.readTree(responseBody);
                JsonNode list = root.path("resultList");
                if (list.isArray() && !list.isEmpty()) {
                    JsonNode item = list.get(0);
                    String unvan = item.path("fonUnvan").asText(normalizedCode + " Yatırım Fonu").trim();
                    String kategori = item.path("fonKategori").asText("Hisse Senedi Fonu").trim();
                    BigDecimal sonFiyat = parseBigDecimal(item.path("sonFiyat"));
                    String manager = deduceManagerFromTitle(unvan);

                    log.info("[TefasClient] TEFAS Fon Künyesi: Fon='{}', Unvan='{}', Kurucu='{}'",
                            normalizedCode, unvan, manager);

                    return Optional.of(TefasFundProfileDto.builder()
                            .fundCode(normalizedCode)
                            .title(unvan)
                            .manager(manager)
                            .category(kategori)
                            .latestPrice(sonFiyat)
                            .annualFeeRatio(new BigDecimal("0.0200"))
                            .isFound(true)
                            .build());
                }
            }
        } catch (Exception e) {
            log.warn("[TefasClient] Fon künyesi TEFAS'tan çekilemedi: Fon='{}' -> {}", normalizedCode, e.getMessage());
        }

        return Optional.empty();
    }

    public String deduceManagerFromTitle(String title) {
        if (title == null || title.isBlank()) {
            return "Bilinmeyen Portföy Yönetimi A.Ş.";
        }

        Matcher matcher = PORTFOY_PATTERN.matcher(title.trim());
        if (matcher.find()) {
            String brandRaw = matcher.group(1).trim();
            if (!brandRaw.isEmpty()) {
                return formatTurkishTitleCase(brandRaw) + " Portföy Yönetimi A.Ş.";
            }
        }

        int idx = title.toUpperCase(Locale.ROOT).indexOf("PORTFÖY");
        if (idx == -1) {
            idx = title.toUpperCase(Locale.ROOT).indexOf("PORTFOY");
        }
        if (idx > 0) {
            String brandRaw = title.substring(0, idx).trim();
            return formatTurkishTitleCase(brandRaw) + " Portföy Yönetimi A.Ş.";
        }

        return "Bilinmeyen Portföy Yönetimi A.Ş.";
    }

    private String formatTurkishTitleCase(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        Locale trLocale = Locale.forLanguageTag("tr-TR");
        String[] words = text.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isBlank()) {
                continue;
            }
            if (w.equalsIgnoreCase("BBVA") || w.equalsIgnoreCase("QNB") || w.equalsIgnoreCase("TEB")
                    || w.equalsIgnoreCase("HSBC") || w.equalsIgnoreCase("ING")) {
                sb.append(w.toUpperCase(trLocale)).append(" ");
            } else {
                String lower = w.toLowerCase(trLocale);
                String firstCharUpper = lower.substring(0, 1).toUpperCase(trLocale);
                String capitalized = firstCharUpper + (lower.length() > 1 ? lower.substring(1) : "");
                sb.append(capitalized).append(" ");
            }
        }
        return sb.toString().trim();
    }

    public String queryDirectEndpoint(String endpoint, Map<String, ?> body) {
        return webClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(String.class)
                .block(Duration.ofSeconds(10));
    }

    public String queryFormEndpoint(String endpoint, MultiValueMap<String, String> formData) {
        return webClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData(formData))
                .retrieve()
                .bodyToMono(String.class)
                .block(Duration.ofSeconds(10));
    }

    public String queryGetEndpoint(String endpoint) {
        return webClient.get()
                .uri(endpoint)
                .retrieve()
                .bodyToMono(String.class)
                .block(Duration.ofSeconds(10));
    }

    Optional<TefasFundDto> parseModernTefasResponse(String jsonResponse, String fundCode) {
        try {
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode list = root.path("resultList");
            if (!list.isArray() || list.isEmpty()) {
                return Optional.empty();
            }
            JsonNode item = list.get(0);
            BigDecimal sonFiyat = parseBigDecimal(item.path("sonFiyat"));
            if (sonFiyat == null || sonFiyat.compareTo(BigDecimal.ZERO) <= 0) {
                return Optional.empty();
            }
            sonFiyat = sonFiyat.setScale(6, RoundingMode.HALF_UP);

            BigDecimal gunlukGetiri = parseBigDecimal(item.path("gunlukGetiri"));
            BigDecimal dailyReturn = null;
            if (gunlukGetiri != null) {
                dailyReturn = gunlukGetiri.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
            }

            BigDecimal payAdet = parseBigDecimal(item.path("payAdet"));
            BigDecimal portBuyukluk = parseBigDecimal(item.path("portBuyukluk"));

            LocalDate priceDate = extractDateFromModernItem(item);
            if (priceDate == null) {
                priceDate = determineCurrentTefasDate();
            }

            return Optional.of(TefasFundDto.builder()
                    .fundCode(fundCode)
                    .priceDate(priceDate)
                    .unitPrice(sonFiyat)
                    .dailyReturn(dailyReturn)
                    .outstandingShares(payAdet)
                    .totalPortfolioValue(portBuyukluk)
                    .fetchedAt(LocalDateTime.now(ISTANBUL_ZONE))
                    .build());
        } catch (Exception e) {
            log.error("[TefasClient] Modern TEFAS JSON ayrıştırma hatası: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private LocalDate extractDateFromModernItem(JsonNode item) {
        for (String field : MODERN_DATE_FIELDS) {
            if (item.has(field)) {
                LocalDate parsed = parseTefasDate(item.path(field));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    public LocalDate determineCurrentTefasDate() {
        LocalDateTime now = LocalDateTime.now(ISTANBUL_ZONE);
        LocalDate date = now.getHour() >= 23
                ? now.toLocalDate()
                : now.toLocalDate().minusDays(1);
        while (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            date = date.minusDays(1);
        }
        return date;
    }

    public List<TefasFundDto> fetchHistoricalPrices(String fundCode, LocalDate startDate, LocalDate endDate) {
        if (fundCode == null || fundCode.trim().isEmpty() || startDate == null || endDate == null) {
            return Collections.emptyList();
        }

        if (startDate.isAfter(endDate)) {
            log.warn("[TefasClient] Başlangıç tarihi bitiş tarihinden sonra olamaz: Start={}, End={}", startDate, endDate);
            return Collections.emptyList();
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        String cacheKey = normalizedCode + ":" + startDate + ":" + endDate;
        Instant now = Instant.now();

        HistoricalCacheEntry cached = historicalCache.get(cacheKey);
        if (cached != null) {
            if (!cached.isExpired(now) && cached.items() != null && !cached.items().isEmpty()) {
                log.trace("[TefasClient] Fon '{}' [{} - {}] tarihsel verisi önbellekten sunuldu ({} gün).",
                        normalizedCode, startDate, endDate, cached.items().size());
                return new ArrayList<>(cached.items());
            }
            historicalCache.remove(cacheKey);
        }

        List<TefasFundDto> results = fetchFromModernTefasHistory(normalizedCode, startDate, endDate);
        if (results.isEmpty()) {
            results = fetchFromLegacyTefasHistory(normalizedCode, startDate, endDate);
        }

        if (results.isEmpty()) {
            log.warn("[TefasClient] Fon '{}' için [{} - {}] aralığında TEFAS verisi bulunamadı.",
                    normalizedCode, startDate, endDate);
            return Collections.emptyList();
        }

        boolean includesTodayOrFuture = !endDate.isBefore(LocalDate.now(ISTANBUL_ZONE));
        Duration ttl = includesTodayOrFuture ? INTRADAY_HISTORICAL_TTL : SETTLED_HISTORICAL_TTL;
        historicalCache.put(cacheKey, new HistoricalCacheEntry(List.copyOf(results), Instant.now().plus(ttl)));
        return new ArrayList<>(results);
    }

    public void evictFundCache(String fundCode) {
        if (fundCode == null || fundCode.isBlank()) {
            return;
        }
        String clean = fundCode.trim().toUpperCase(Locale.ROOT);
        cache.remove(clean);
        synchronized (historicalCache) {
            historicalCache.keySet().removeIf(k -> {
                String upperKey = k.toUpperCase(Locale.ROOT);
                return upperKey.equals(clean) || upperKey.startsWith(clean + ":") || upperKey.startsWith(clean + "_");
            });
        }
        log.debug("[TefasClient] Fon '{}' için TEFAS önbelleği temizlendi.", clean);
    }

    static int selectModernPeriodMonths(LocalDate startDate, LocalDate referenceToday) {
        long daysAgo = Math.max(0, ChronoUnit.DAYS.between(startDate, referenceToday));
        if (daysAgo <= 75) {
            return 3;
        } else if (daysAgo <= 165) {
            return 6;
        } else if (daysAgo <= 350) {
            return 12;
        } else if (daysAgo <= 1080) {
            return 36;
        } else {
            return 60;
        }
    }

    private static int nextLargerPeriod(int currentPeriod) {
        return switch (currentPeriod) {
            case 3 -> 6;
            case 6 -> 12;
            case 12 -> 36;
            case 36 -> 60;
            default -> 60;
        };
    }

    private List<TefasFundDto> fetchFromModernTefasHistory(String normalizedCode, LocalDate startDate, LocalDate endDate) {
        LocalDate today = LocalDate.now(ISTANBUL_ZONE);
        int periyod = selectModernPeriodMonths(startDate, today);

        List<TefasFundDto> allRecords = queryModernHistoryPeriod(normalizedCode, periyod);
        if (!allRecords.isEmpty()) {
            LocalDate earliestReturned = allRecords.get(0).getPriceDate();
            if (earliestReturned != null && earliestReturned.isAfter(startDate.plusDays(4)) && periyod < 60) {
                int expandedPeriod = nextLargerPeriod(periyod);
                log.info("[TefasClient] Fon '{}' periyod={} en eski tarih={} > başlangıç={}, periyod={} deneniyor.",
                        normalizedCode, periyod, earliestReturned, startDate, expandedPeriod);
                List<TefasFundDto> expandedRecords = queryModernHistoryPeriod(normalizedCode, expandedPeriod);
                if (!expandedRecords.isEmpty()) {
                    allRecords = expandedRecords;
                }
            }
        }

        if (allRecords.isEmpty()) {
            return Collections.emptyList();
        }

        List<TefasFundDto> inRange = new ArrayList<>(allRecords.stream()
                .filter(dto -> dto.getPriceDate() != null
                        && !dto.getPriceDate().isBefore(startDate)
                        && !dto.getPriceDate().isAfter(endDate))
                .toList());

        log.info("[TefasClient] Modern TEFAS tarihsel verisi alındı: Fon='{}', Gelen={}, Aralıktaki={}",
                normalizedCode, allRecords.size(), inRange.size());
        return inRange;
    }

    private List<TefasFundDto> queryModernHistoryPeriod(String normalizedCode, int periyod) {
        try {
            Map<String, Object> payload = Map.of(
                    "fonKodu", normalizedCode,
                    "dil", "TR",
                    "periyod", periyod
            );

            String responseBody = webClient.post()
                    .uri(TEFAS_HISTORY_ENDPOINT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            if (responseBody != null && !responseBody.isBlank()) {
                return parseTefasResponse(responseBody, normalizedCode);
            }
        } catch (Exception e) {
            log.warn("[TefasClient] Modern TEFAS tarihsel sorgu hatası: Fon='{}', Periyod={} -> {}",
                    normalizedCode, periyod, e.getMessage());
        }
        return Collections.emptyList();
    }

    private List<TefasFundDto> fetchFromLegacyTefasHistory(String normalizedCode, LocalDate startDate, LocalDate endDate) {
        long daysBetween = ChronoUnit.DAYS.between(startDate, endDate);
        List<TefasFundDto> allResults = new ArrayList<>();

        if (daysBetween > MAX_TEFAS_QUERY_DAYS) {
            LocalDate chunkStart = startDate;
            while (!chunkStart.isAfter(endDate)) {
                LocalDate chunkEnd = chunkStart.plusDays(MAX_TEFAS_QUERY_DAYS - 1);
                if (chunkEnd.isAfter(endDate)) {
                    chunkEnd = endDate;
                }
                List<TefasFundDto> chunkList = fetchHistoricalPricesChunk(normalizedCode, chunkStart, chunkEnd);
                allResults.addAll(chunkList);
                chunkStart = chunkEnd.plusDays(1);
            }
        } else {
            allResults = fetchHistoricalPricesChunk(normalizedCode, startDate, endDate);
        }

        if (allResults.isEmpty()) {
            return Collections.emptyList();
        }

        Map<LocalDate, TefasFundDto> uniqueByDate = new TreeMap<>();
        for (TefasFundDto dto : allResults) {
            if (dto.getPriceDate() != null) {
                uniqueByDate.put(dto.getPriceDate(), dto);
            }
        }
        List<TefasFundDto> sortedList = new ArrayList<>(uniqueByDate.values());

        for (int i = 1; i < sortedList.size(); i++) {
            BigDecimal previousPrice = sortedList.get(i - 1).getUnitPrice();
            BigDecimal currentPrice = sortedList.get(i).getUnitPrice();
            if (previousPrice != null && previousPrice.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal dailyReturn = currentPrice.subtract(previousPrice)
                        .divide(previousPrice, 6, RoundingMode.HALF_UP);
                sortedList.get(i).setDailyReturn(dailyReturn);
            }
        }

        return sortedList;
    }

    private List<TefasFundDto> fetchHistoricalPricesChunk(String normalizedCode, LocalDate startDate, LocalDate endDate) {
        String formattedStart = startDate.format(TEFAS_DATE_FORMATTER);
        String formattedEnd = endDate.format(TEFAS_DATE_FORMATTER);

        List<TefasFundDto> results = executeLegacyTefasQuery(normalizedCode, formattedStart, formattedEnd, "YAT");
        if (!results.isEmpty()) {
            return results;
        }
        return executeLegacyTefasQuery(normalizedCode, formattedStart, formattedEnd, "EMK");
    }

    private List<TefasFundDto> executeLegacyTefasQuery(
            String normalizedCode, String formattedStart, String formattedEnd, String fontip) {
        try {
            String responseBody = webClient.post()
                    .uri(TEFAS_LEGACY_ENDPOINT)
                    .header("Referer", "https://www.tefas.gov.tr/TarihselVeriler.aspx")
                    .header("Origin", "https://www.tefas.gov.tr")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(BodyInserters.fromFormData("fontip", fontip)
                            .with("sfontur", "")
                            .with("fonkod", normalizedCode)
                            .with("bastarih", formattedStart)
                            .with("bittarih", formattedEnd))
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(15));

            if (responseBody == null || responseBody.trim().isEmpty()) {
                return Collections.emptyList();
            }

            return parseTefasResponse(responseBody, normalizedCode);

        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public List<TefasFundDto> parseTefasResponse(String jsonResponse, String fundCode) {
        if (jsonResponse == null || jsonResponse.trim().isEmpty()) {
            return Collections.emptyList();
        }

        List<TefasFundDto> dtoList = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(ISTANBUL_ZONE);

        try {
            JsonNode rootNode = objectMapper.readTree(jsonResponse);
            JsonNode dataArray = rootNode.path("data");

            if (!dataArray.isArray() || dataArray.isEmpty()) {
                dataArray = rootNode.path("resultList");
            }

            if (!dataArray.isArray() || dataArray.isEmpty()) {
                log.debug("[TefasClient] TEFAS yanıtında veri dizisi boş: Fon='{}'", fundCode);
                return Collections.emptyList();
            }

            for (JsonNode item : dataArray) {
                BigDecimal unitPrice = parseBigDecimal(
                        item.has("sonFiyat") ? item.path("sonFiyat")
                                : (item.has("fiyat") ? item.path("fiyat") : item.path("FIYAT")));
                if (unitPrice == null || unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                unitPrice = unitPrice.setScale(6, RoundingMode.HALF_UP);

                BigDecimal outstandingShares = parseBigDecimal(
                        item.has("payAdet") ? item.path("payAdet") : item.path("TEDPAYSAYISI"));

                BigDecimal totalPortfolioValue = parseBigDecimal(
                        item.has("portBuyukluk") ? item.path("portBuyukluk") : item.path("PORTFOYBUYUKLUK"));

                LocalDate priceDate = extractDateFromModernItem(item);
                if (priceDate == null) {
                    priceDate = determineCurrentTefasDate();
                }
                if (priceDate == null) {
                    continue;
                }

                dtoList.add(TefasFundDto.builder()
                        .fundCode(fundCode)
                        .priceDate(priceDate)
                        .unitPrice(unitPrice)
                        .outstandingShares(outstandingShares)
                        .totalPortfolioValue(totalPortfolioValue)
                        .fetchedAt(now)
                        .build());
            }

            dtoList.sort(Comparator.comparing(TefasFundDto::getPriceDate));

            for (int i = 1; i < dtoList.size(); i++) {
                BigDecimal previousPrice = dtoList.get(i - 1).getUnitPrice();
                BigDecimal currentPrice = dtoList.get(i).getUnitPrice();
                if (previousPrice != null && previousPrice.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal dailyReturn = currentPrice.subtract(previousPrice)
                            .divide(previousPrice, 6, RoundingMode.HALF_UP);
                    dtoList.get(i).setDailyReturn(dailyReturn);
                }
            }

            log.info("[TefasClient] TEFAS verisi ayrıştırıldı: Fon='{}', Kayıt={}", fundCode, dtoList.size());
            return dtoList;

        } catch (Exception e) {
            log.error("[TefasClient] TEFAS JSON ayrıştırma hatası: Fon='{}' -> {}", fundCode, e.getMessage());
            return Collections.emptyList();
        }
    }

    private LocalDate parseTefasDate(JsonNode dateNode) {
        if (dateNode == null || dateNode.isMissingNode() || dateNode.isNull()) {
            return null;
        }

        String rawDate = dateNode.asText().trim();
        if (rawDate.isEmpty()) {
            return null;
        }

        if (rawDate.matches("^\\d+$")) {
            try {
                long millis = Long.parseLong(rawDate);
                return Instant.ofEpochMilli(millis)
                        .atZone(ISTANBUL_ZONE)
                        .toLocalDate();
            } catch (Exception ignored) {
            }
        }

        if (rawDate.contains("T")) {
            try {
                return OffsetDateTime.parse(rawDate)
                        .atZoneSameInstant(ISTANBUL_ZONE)
                        .toLocalDate();
            } catch (Exception ignored) {
            }
            try {
                return Instant.parse(rawDate)
                        .atZone(ISTANBUL_ZONE)
                        .toLocalDate();
            } catch (Exception ignored) {
            }
        }

        String datePart = rawDate.contains("T") ? rawDate.substring(0, rawDate.indexOf('T'))
                : (rawDate.contains(" ") ? rawDate.substring(0, rawDate.indexOf(' ')) : rawDate);

        try {
            return LocalDate.parse(datePart, TEFAS_DATE_FORMATTER);
        } catch (Exception ignored) {
        }

        try {
            return LocalDate.parse(datePart, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (Exception ignored) {
        }

        log.warn("[TefasClient] Tanınmayan TEFAS tarih formatı: '{}'", rawDate);
        return null;
    }

    BigDecimal parseBigDecimal(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        try {
            if (node.isNumber()) {
                return node.decimalValue();
            }
            String text = node.asText().trim();
            if (text.isEmpty()) {
                return null;
            }
            int lastDot = text.lastIndexOf('.');
            int lastComma = text.lastIndexOf(',');
            if (lastDot >= 0 && lastComma >= 0) {
                if (lastComma > lastDot) {
                    text = text.replace(".", "").replace(",", ".");
                } else {
                    text = text.replace(",", "");
                }
            } else if (lastComma >= 0) {
                long commaCount = text.chars().filter(ch -> ch == ',').count();
                text = commaCount > 1 ? text.replace(",", "") : text.replace(",", ".");
            } else if (lastDot >= 0) {
                long dotCount = text.chars().filter(ch -> ch == '.').count();
                if (dotCount > 1) {
                    text = text.replace(".", "");
                }
            }
            return new BigDecimal(text);
        } catch (Exception e) {
            return null;
        }
    }
}
