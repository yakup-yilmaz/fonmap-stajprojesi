package com.fonmap.infrastructure.client.yahoo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fonmap.infrastructure.client.HistoricalPriceProvider;
import com.fonmap.infrastructure.service.InstrumentClassificationService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Yahoo Finance v8 Chart API üzerinden backtest ve ağırlık kalibrasyonu için tarihsel günlük kapanış serilerini çeker.
 * Bellek içi LRU (L1) ve Redis (L2) iki katmanlı önbellekleme ile dış API yükünü sınırlar.
 */
@Slf4j
@Component("yahooFinanceHistoricalPriceProvider")
public class YahooFinanceHistoricalPriceProvider implements HistoricalPriceProvider {

    private static final String PROVIDER_NAME = "YAHOO_HISTORICAL";
    private static final String YAHOO_BASE_URL = "https://query1.finance.yahoo.com/v8/finance/chart";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final Duration REDIS_CACHE_TTL = Duration.ofHours(24);
    private static final int MAX_MEMORY_CACHE_ENTRIES = 2_000;
    private static final Duration INTRADAY_L1_TTL = Duration.ofMinutes(5);
    private static final Duration HISTORICAL_L1_TTL = Duration.ofHours(24);

    private record TimedHistoricalEntry(Map<LocalDate, BigDecimal> prices, Instant expiresAt) {
        boolean isExpired(Instant now) {
            return now.isAfter(expiresAt);
        }
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final RedisTemplate<String, Object> redisTemplate;
    private final InstrumentClassificationService classificationService;
    private final ExecutorService batchExecutor;

    private final Map<String, TimedHistoricalEntry> memoryCache =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TimedHistoricalEntry> eldest) {
                    return size() > MAX_MEMORY_CACHE_ENTRIES;
                }
            });

    @Autowired
    public YahooFinanceHistoricalPriceProvider(
            ObjectMapper objectMapper,
            @Autowired(required = false) @Qualifier("genericRedisTemplate") RedisTemplate<String, Object> redisTemplate,
            @Autowired(required = false) InstrumentClassificationService classificationService) {
        this(buildDefaultRestClient(), objectMapper, redisTemplate, classificationService);
    }

    public YahooFinanceHistoricalPriceProvider(
            ObjectMapper objectMapper,
            RedisTemplate<String, Object> redisTemplate) {
        this(buildDefaultRestClient(), objectMapper, redisTemplate, new InstrumentClassificationService());
    }

    public YahooFinanceHistoricalPriceProvider(
            RestClient restClient,
            ObjectMapper objectMapper,
            RedisTemplate<String, Object> redisTemplate) {
        this(restClient, objectMapper, redisTemplate, new InstrumentClassificationService());
    }

    public YahooFinanceHistoricalPriceProvider(
            RestClient restClient,
            ObjectMapper objectMapper,
            RedisTemplate<String, Object> redisTemplate,
            InstrumentClassificationService classificationService) {
        this.restClient = restClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.redisTemplate = redisTemplate;
        this.classificationService = classificationService != null
                ? classificationService
                : new InstrumentClassificationService();
        this.batchExecutor = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "yahoo-hist-worker");
            t.setDaemon(true);
            return t;
        });
    }

    private static RestClient buildDefaultRestClient() {
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));

        return RestClient.builder()
                .baseUrl(YAHOO_BASE_URL)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @PreDestroy
    public void shutdown() {
        batchExecutor.shutdownNow();
    }

    @Override
    public Map<LocalDate, BigDecimal> getHistoricalCloses(String symbol, LocalDate startDate, LocalDate endDate) {
        if (symbol == null || symbol.isBlank() || startDate == null || endDate == null) {
            return Collections.emptyMap();
        }

        if (startDate.isAfter(endDate)) {
            log.warn("[{}] Başlangıç tarihi bitiş tarihinden sonra olamaz: Start={}, End={}",
                    PROVIDER_NAME, startDate, endDate);
            return Collections.emptyMap();
        }

        String normalizedSymbol = normalizeSymbol(symbol);

        if (classificationService.isNonTradableForEquityHistory(normalizedSymbol, null, null)) {
            log.trace("[{}] '{}' borsa işlem enstrümanı değil (Repo/Mevduat/Tahvil), atlandı.",
                    PROVIDER_NAME, normalizedSymbol);
            return Collections.emptyMap();
        }

        String cacheKey = buildCacheKey(normalizedSymbol, startDate, endDate);
        Instant now = Instant.now();
        boolean includesTodayOrFuture = !endDate.isBefore(LocalDate.now(ISTANBUL_ZONE));
        Duration l1Ttl = includesTodayOrFuture ? INTRADAY_L1_TTL : HISTORICAL_L1_TTL;

        TimedHistoricalEntry l1Entry = memoryCache.get(cacheKey);
        if (l1Entry != null) {
            if (!l1Entry.isExpired(now)) {
                return new TreeMap<>(l1Entry.prices());
            }
            memoryCache.remove(cacheKey);
        }

        Map<LocalDate, BigDecimal> l2Result = includesTodayOrFuture ? null : getFromRedis(cacheKey);
        if (l2Result != null && !l2Result.isEmpty()) {
            Map<LocalDate, BigDecimal> immutableCopy = Map.copyOf(l2Result);
            memoryCache.put(cacheKey, new TimedHistoricalEntry(immutableCopy, now.plus(l1Ttl)));
            return new TreeMap<>(immutableCopy);
        }

        String yahooTicker = formatYahooTicker(normalizedSymbol);
        long epochStart = startDate.atStartOfDay(ISTANBUL_ZONE).toEpochSecond();
        long epochEnd = endDate.atTime(23, 59, 59).atZone(ISTANBUL_ZONE).toEpochSecond();

        try {
            String jsonResponse = restClient.get()
                    .uri("/{ticker}?period1={start}&period2={end}&interval=1d", yahooTicker, epochStart, epochEnd)
                    .retrieve()
                    .body(String.class);

            if (jsonResponse == null || jsonResponse.isBlank()) {
                log.warn("[{}] '{}' için Yahoo boş yanıt döndü.", PROVIDER_NAME, yahooTicker);
                return Collections.emptyMap();
            }

            Map<LocalDate, BigDecimal> parsedPrices = parseYahooChartResponse(jsonResponse, startDate, endDate);

            if (!parsedPrices.isEmpty()) {
                Map<LocalDate, BigDecimal> immutableCopy = Map.copyOf(parsedPrices);
                memoryCache.put(cacheKey, new TimedHistoricalEntry(immutableCopy, Instant.now().plus(l1Ttl)));
                if (!includesTodayOrFuture) {
                    putToRedis(cacheKey, immutableCopy);
                }
                log.info("[{}] '{}' başarıyla alındı: {} borsa işlem günü.",
                        PROVIDER_NAME, normalizedSymbol, parsedPrices.size());
            } else {
                log.warn("[{}] '{}' için belirtilen aralıkta borsa kapanış verisi bulunamadı: [{} - {}]",
                        PROVIDER_NAME, normalizedSymbol, startDate, endDate);
            }

            return new TreeMap<>(parsedPrices);

        } catch (Exception e) {
            log.error("[{}] '{}' tarihsel veri çekilirken hata: {}", PROVIDER_NAME, normalizedSymbol, e.getMessage());
            return Collections.emptyMap();
        }
    }

    @Override
    public Map<String, Map<LocalDate, BigDecimal>> getHistoricalClosesBatch(
            List<String> symbols, LocalDate startDate, LocalDate endDate) {
        if (symbols == null || symbols.isEmpty() || startDate == null || endDate == null) {
            return Collections.emptyMap();
        }

        Map<String, Map<LocalDate, BigDecimal>> resultMap = new ConcurrentHashMap<>();

        List<CompletableFuture<Void>> futures = symbols.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .distinct()
                .map(symbol -> CompletableFuture.runAsync(() -> {
                    try {
                        Map<LocalDate, BigDecimal> closes = getHistoricalCloses(symbol, startDate, endDate);
                        if (closes != null && !closes.isEmpty()) {
                            resultMap.put(normalizeSymbol(symbol), closes);
                        }
                    } catch (Exception e) {
                        log.warn("[{}] Toplu çekimde '{}' alınamadı: {}", PROVIDER_NAME, symbol, e.getMessage());
                    }
                }, batchExecutor))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        return resultMap;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    public Map<LocalDate, BigDecimal> parseYahooChartResponse(String jsonResponse, LocalDate startDate, LocalDate endDate) {
        if (jsonResponse == null || jsonResponse.isBlank()) {
            return Collections.emptyMap();
        }

        Map<LocalDate, BigDecimal> closesMap = new TreeMap<>();

        try {
            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode resultNode = root.path("chart").path("result");

            if (!resultNode.isArray() || resultNode.isEmpty()) {
                return Collections.emptyMap();
            }

            JsonNode chartItem = resultNode.get(0);
            JsonNode timestampNode = chartItem.path("timestamp");
            JsonNode quoteNode = chartItem.path("indicators").path("quote");

            if (!timestampNode.isArray() || timestampNode.isEmpty() || !quoteNode.isArray() || quoteNode.isEmpty()) {
                return Collections.emptyMap();
            }

            JsonNode closeArray = quoteNode.get(0).path("close");
            if (!closeArray.isArray()) {
                return Collections.emptyMap();
            }

            int size = Math.min(timestampNode.size(), closeArray.size());
            for (int i = 0; i < size; i++) {
                JsonNode timeNode = timestampNode.get(i);
                JsonNode priceNode = closeArray.get(i);

                if (timeNode == null || !timeNode.isNumber() || priceNode == null || priceNode.isNull() || !priceNode.isNumber()) {
                    continue;
                }

                long epochSec = timeNode.asLong();
                LocalDate priceDate = Instant.ofEpochSecond(epochSec).atZone(ISTANBUL_ZONE).toLocalDate();

                if (priceDate.isBefore(startDate) || priceDate.isAfter(endDate)) {
                    continue;
                }

                BigDecimal closeRaw = priceNode.decimalValue();
                if (closeRaw == null || closeRaw.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }

                closesMap.put(priceDate, closeRaw.setScale(4, RoundingMode.HALF_UP));
            }

            return closesMap;

        } catch (Exception e) {
            log.error("[{}] Yahoo chart JSON ayrıştırma hatası: {}", PROVIDER_NAME, e.getMessage());
            return Collections.emptyMap();
        }
    }

    public String formatYahooTicker(String symbol) {
        if (symbol == null) {
            return "";
        }
        String upper = symbol.trim().toUpperCase(Locale.ROOT);

        if (upper.endsWith(".IS") || upper.endsWith("=X") || upper.endsWith("=F")) {
            return upper;
        }

        String compact = upper.replace("/", "");
        if (compact.equals("USD") || compact.equals("USDTRY")
                || compact.equals("EUR") || compact.equals("EURTRY")
                || compact.equals("GBP") || compact.equals("GBPTRY")
                || compact.equals("CHF") || compact.equals("CHFTRY")
                || compact.equals("JPY") || compact.equals("JPYTRY")) {
            String base = compact.endsWith("TRY") ? compact : compact + "TRY";
            return base + "=X";
        }

        if (upper.equals("ALTIN") || upper.equals("GOLD") || upper.equals("XAUUSD")) {
            return "GC=F";
        }

        return upper + ".IS";
    }

    public String normalizeSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        String s = symbol.trim().toUpperCase(Locale.ROOT);
        if (s.endsWith(".IS")) {
            s = s.substring(0, s.length() - 3);
        }
        if (s.endsWith("=X")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    private String buildCacheKey(String symbol, LocalDate startDate, LocalDate endDate) {
        return String.format("fonmap:hist_price:%s:%s:%s", symbol, startDate, endDate);
    }

    private Map<LocalDate, BigDecimal> getFromRedis(String key) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            Object val = redisTemplate.opsForValue().get(key);
            if (val instanceof Map<?, ?> rawMap) {
                Map<LocalDate, BigDecimal> converted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                    LocalDate d = LocalDate.parse(entry.getKey().toString());
                    BigDecimal p = new BigDecimal(entry.getValue().toString());
                    converted.put(d, p);
                }
                return converted;
            }
        } catch (Exception e) {
            log.trace("[{}] Redis okuma hatası (Key: {}): {}", PROVIDER_NAME, key, e.getMessage());
        }
        return null;
    }

    private void putToRedis(String key, Map<LocalDate, BigDecimal> map) {
        if (redisTemplate == null || map == null || map.isEmpty()) {
            return;
        }
        try {
            Map<String, String> stringMap = new HashMap<>();
            map.forEach((k, v) -> stringMap.put(k.toString(), v.toString()));
            redisTemplate.opsForValue().set(key, stringMap, REDIS_CACHE_TTL);
        } catch (Exception e) {
            log.trace("[{}] Redis yazma hatası (Key: {}): {}", PROVIDER_NAME, key, e.getMessage());
        }
    }
}
