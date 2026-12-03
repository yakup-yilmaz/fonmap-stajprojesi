package com.fonmap.infrastructure.client.bigpara;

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
 * Bigpara piyasa API'si üzerinden BIST hisse ve endeks anlık fiyatlarını çeken yedek (fallback) fiyat sağlayıcısı.
 * Toplu sembol sorgularını sabit iş parçacığı havuzuyla paralel olarak yürütür.
 */
@Slf4j
@Component("bigparaPriceProvider")
public class BigparaPriceProvider implements PriceProvider {

    private static final String PROVIDER_NAME = "BIGPARA";
    private static final String BIGPARA_BASE_URL = "https://api-bigpara.hurriyet.com.tr/api/trade/offset/filter";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final List<String> TICKER_FIELDS = List.of("s", "k", "kod", "sembol", "code", "symbol");

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ExecutorService batchExecutor;

    @Autowired
    public BigparaPriceProvider(ObjectMapper objectMapper) {
        this(objectMapper, buildDefaultRestClient());
    }

    public BigparaPriceProvider(ObjectMapper objectMapper, RestClient restClient) {
        this.objectMapper = objectMapper;
        this.restClient = restClient;
        this.batchExecutor = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "bigpara-price-worker");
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
                .baseUrl(BIGPARA_BASE_URL)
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
        String cleanTicker = cleanSymbol(symbol);
        log.debug("[{}] '{}' (Bigpara: '{}') için fiyat çekiliyor...", PROVIDER_NAME, symbol, cleanTicker);

        try {
            String jsonResponse = restClient.get()
                    .uri("?query={ticker}", cleanTicker)
                    .retrieve()
                    .body(String.class);

            if (jsonResponse == null || jsonResponse.isBlank()) {
                throw new PriceProviderException(PROVIDER_NAME, symbol, "Boş yanıt alındı.");
            }

            JsonNode root = objectMapper.readTree(jsonResponse);
            JsonNode dataArray = root.path("data");

            if (!dataArray.isArray() || dataArray.isEmpty()) {
                throw new PriceProviderException(PROVIDER_NAME, symbol, "Bigpara veri dönmedi veya sembol bulunamadı.");
            }

            JsonNode itemNode = findExactMatchingNode(dataArray, cleanTicker);
            if (itemNode == null) {
                throw new PriceProviderException(PROVIDER_NAME, symbol,
                        "Bigpara yanıtında '" + cleanTicker + "' ile birebir eşleşen kayıt bulunamadı.");
            }

            BigDecimal currentPrice = extractPositiveDecimal(itemNode.path("c"));
            if (currentPrice == null) {
                currentPrice = extractPositiveDecimal(itemNode.path("a"));
            }
            if (currentPrice == null) {
                currentPrice = extractPositiveDecimal(itemNode.path("b"));
            }

            BigDecimal change = extractDecimal(itemNode.path("ch"));
            BigDecimal previousClose = null;
            if (currentPrice != null && change != null) {
                BigDecimal candidate = currentPrice.subtract(change);
                if (candidate.compareTo(BigDecimal.ZERO) > 0) {
                    previousClose = candidate;
                }
            }
            if (previousClose == null) {
                previousClose = extractPositiveDecimal(itemNode.path("o"));
            }
            if (previousClose == null) {
                previousClose = currentPrice;
            }

            if (currentPrice == null || previousClose == null
                    || currentPrice.compareTo(BigDecimal.ZERO) <= 0
                    || previousClose.compareTo(BigDecimal.ZERO) <= 0) {
                throw new PriceProviderException(PROVIDER_NAME, symbol,
                        String.format("Geçersiz fiyat: anlık=%s, dünkü=%s", currentPrice, previousClose));
            }

            MarketPriceDto dto = MarketPriceDto.of(cleanTicker, currentPrice, previousClose, PROVIDER_NAME);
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

    private JsonNode findExactMatchingNode(JsonNode dataArray, String expectedTicker) {
        boolean anyNodeHadTickerField = false;
        for (JsonNode item : dataArray) {
            String candidateTicker = extractItemTicker(item);
            if (candidateTicker != null) {
                anyNodeHadTickerField = true;
                if (cleanSymbol(candidateTicker).equals(expectedTicker)) {
                    return item;
                }
            }
        }
        if (!anyNodeHadTickerField && dataArray.size() == 1) {
            return dataArray.get(0);
        }
        return null;
    }

    private String extractItemTicker(JsonNode item) {
        for (String field : TICKER_FIELDS) {
            JsonNode node = item.path(field);
            if (node != null && !node.isMissingNode() && !node.isNull() && node.isTextual()) {
                String value = node.asText().trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return null;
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
                        log.warn("[{}] '{}' çekilemedi: {}", PROVIDER_NAME, symbol, e.getMessage());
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
                    "Toplu Bigpara fiyat istegi tamamen basarisiz oldu (0/" + cleanSymbols.size() + ").");
        }
        return results;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    private BigDecimal extractPositiveDecimal(JsonNode node) {
        BigDecimal value = extractDecimal(node);
        return (value != null && value.compareTo(BigDecimal.ZERO) > 0) ? value : null;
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
        if (text.contains(".") && text.contains(",")) {
            if (text.lastIndexOf(',') > text.lastIndexOf('.')) {
                text = text.replace(".", "").replace(",", ".");
            } else {
                text = text.replace(",", "");
            }
        } else if (text.contains(",")) {
            long commaCount = text.chars().filter(ch -> ch == ',').count();
            text = commaCount > 1 ? text.replace(",", "") : text.replace(",", ".");
        } else if (text.chars().filter(ch -> ch == '.').count() > 1) {
            text = text.replace(".", "");
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String cleanSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        String upper = symbol.trim().toUpperCase(Locale.ROOT);
        if (upper.endsWith(".IS")) {
            return upper.substring(0, upper.length() - 3);
        }
        return upper;
    }
}
