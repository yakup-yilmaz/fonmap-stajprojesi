package com.fonmap.infrastructure.client.yahoo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fonmap.infrastructure.client.PriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.exception.PriceProviderException;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Yahoo Finance v8 Chart API üzerinden BIST hisseleri, döviz kurları, endeks ve emtiaların
 * anlık fiyat ve önceki kapanış verilerini çeken birincil fiyat sağlayıcısı.
 */
@Slf4j
@Component("yahooFinancePriceProvider")
public class YahooFinancePriceProvider implements PriceProvider {

    private static final String PROVIDER_NAME = "YAHOO_FINANCE";
    private static final String YAHOO_BASE_URL = "https://query1.finance.yahoo.com/v8/finance/chart";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final ExecutorService batchExecutor;

    @Autowired
    public YahooFinancePriceProvider(ObjectMapper objectMapper) {
        this(objectMapper, buildDefaultRestClient());
    }

    public YahooFinancePriceProvider(ObjectMapper objectMapper, RestClient restClient) {
        this.objectMapper = objectMapper;
        this.restClient = restClient;
        this.batchExecutor = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "yahoo-price-worker");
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
    public MarketPriceDto getPrice(String symbol) {
        String yahooTicker = formatYahooTicker(symbol);
        log.debug("[{}] '{}' (Yahoo: '{}') için fiyat çekiliyor...", PROVIDER_NAME, symbol, yahooTicker);

        try {
            String jsonResponse = restClient.get()
                    .uri("/{ticker}", yahooTicker)
                    .retrieve()
                    .body(String.class);

            if (jsonResponse == null || jsonResponse.isBlank()) {
                throw new PriceProviderException(PROVIDER_NAME, symbol, "Boş yanıt alındı.");
            }

            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode resultNode = root.path("chart").path("result");

            if (!resultNode.isArray() || resultNode.isEmpty()) {
                JsonNode errorNode = root.path("chart").path("error");
                String errorDesc = errorNode.isMissingNode() ? "Bilinmeyen API hatası" : errorNode.toString();
                throw new PriceProviderException(PROVIDER_NAME, symbol, "Yahoo hata döndü: " + errorDesc);
            }

            JsonNode metaNode = resultNode.get(0).path("meta");
            if (metaNode.isMissingNode()) {
                throw new PriceProviderException(PROVIDER_NAME, symbol, "JSON içinde 'meta' alanı bulunamadı.");
            }

            BigDecimal currentPrice = extractDecimal(metaNode.path("regularMarketPrice"));
            BigDecimal previousClose = extractDecimal(metaNode.path("previousClose"));

            if (previousClose == null || previousClose.compareTo(BigDecimal.ZERO) <= 0) {
                previousClose = extractDecimal(metaNode.path("chartPreviousClose"));
            }

            boolean currentValid = currentPrice != null && currentPrice.compareTo(BigDecimal.ZERO) > 0;
            boolean prevValid = previousClose != null && previousClose.compareTo(BigDecimal.ZERO) > 0;

            if (!currentValid && prevValid) {
                log.info("[{}] '{}' seans dışı veya ilk işlem yok: previousClose ({}) baz alınıyor.",
                        PROVIDER_NAME, symbol, previousClose);
                currentPrice = previousClose;
                currentValid = true;
            } else if (!prevValid && currentValid) {
                log.info("[{}] '{}' önceki kapanış verisi yok, anlık fiyat ({}) baz alınıyor.",
                        PROVIDER_NAME, symbol, currentPrice);
                previousClose = currentPrice;
                prevValid = true;
            }

            if (!currentValid || !prevValid) {
                throw new PriceProviderException(PROVIDER_NAME, symbol,
                        String.format("Geçersiz fiyat değerleri: anlık=%s, dünkü=%s", currentPrice, previousClose));
            }

            MarketPriceDto dto = MarketPriceDto.of(symbol.trim().toUpperCase(Locale.ROOT), currentPrice, previousClose, PROVIDER_NAME);
            log.debug("[{}] '{}' çekildi: Anlık={}, Dünkü={}, Değişim={}",
                    PROVIDER_NAME, symbol, currentPrice, previousClose, dto.getDailyChangeRatio());
            return dto;

        } catch (PriceProviderException ppe) {
            throw ppe;
        } catch (Exception e) {
            log.error("[{}] '{}' fiyatı çekilirken beklenmedik hata: {}", PROVIDER_NAME, symbol, e.getMessage());
            throw new PriceProviderException(PROVIDER_NAME, symbol, e.getMessage(), e);
        }
    }

    @Override
    public List<MarketPriceDto> getPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }

        List<String> cleanSymbols = symbols.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();
        if (cleanSymbols.isEmpty()) {
            return List.of();
        }

        List<CompletableFuture<MarketPriceDto>> futures = cleanSymbols.stream()
                .map(symbol -> CompletableFuture.supplyAsync(() -> {
                    try {
                        return getPrice(symbol);
                    } catch (Exception e) {
                        log.warn("[{}] '{}' çekilemedi, diğerleri devam ediyor: {}", PROVIDER_NAME, symbol, e.getMessage());
                        return null;
                    }
                }, batchExecutor))
                .toList();

        List<MarketPriceDto> results = futures.stream()
                .map(CompletableFuture::join)
                .filter(Objects::nonNull)
                .toList();

        if (results.isEmpty()) {
            throw new PriceProviderException(PROVIDER_NAME, cleanSymbols.get(0),
                    "Toplu Yahoo fiyat istegi tamamen basarisiz oldu (0/" + cleanSymbols.size() + ").");
        }
        return results;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    private BigDecimal extractDecimal(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        String text = node.asText("").trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String formatYahooTicker(String symbol) {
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
}
