package com.fonmap.infrastructure.cache;

import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;

/**
 * Dış fiyat sağlayıcılarından çekilen canlı fiyat verilerini Redis üzerinde TTL bazlı önbellekler.
 * Hisseler ve döviz için 60 saniye, politika/repo faizi için 24 saat TTL uygular;
 * Redis kesintilerinde hata fırlatmak yerine sessiz fallback davranışı gösterir.
 */
@Slf4j
@Service
public class PriceCacheService {

    private static final String PRICE_KEY_PREFIX = "fonmap:price:";

    public static final Duration DEFAULT_PRICE_TTL = Duration.ofSeconds(60);

    public static final Duration REPO_RATE_TTL = Duration.ofHours(24);

    private final RedisTemplate<String, MarketPriceDto> redisTemplate;

    public PriceCacheService(@Qualifier("priceRedisTemplate") RedisTemplate<String, MarketPriceDto> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void putPrice(MarketPriceDto priceDto) {
        if (priceDto == null || priceDto.getSymbol() == null || priceDto.getSymbol().isBlank()) {
            return;
        }

        String symbol = normalizeSymbol(priceDto.getSymbol());
        Duration ttl = isRepoSymbol(symbol) ? REPO_RATE_TTL : DEFAULT_PRICE_TTL;
        putPrice(symbol, priceDto, ttl);
    }

    public void putPrice(String symbol, MarketPriceDto priceDto, Duration ttl) {
        if (priceDto == null || symbol == null || symbol.isBlank()) {
            return;
        }

        String key = buildKey(symbol);
        try {
            redisTemplate.opsForValue().set(key, priceDto, ttl);
            log.trace("[Redis Cache] Fiyat yazıldı -> Key: '{}', Fiyat: {}, TTL: {}s", 
                    key, priceDto.getCurrentPrice(), ttl.toSeconds());
        } catch (Exception e) {
            log.warn("[Redis Cache] Fiyat yazılamadı (Redis erişilemez olabilir): Key: '{}', Hata: {}", 
                    key, e.getMessage());
        }
    }

    public void putPrices(List<MarketPriceDto> priceList) {
        if (priceList == null || priceList.isEmpty()) {
            return;
        }

        for (MarketPriceDto dto : priceList) {
            putPrice(dto);
        }
    }

    public Optional<MarketPriceDto> getPrice(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return Optional.empty();
        }

        String cleanSymbol = normalizeSymbol(symbol);
        String key = buildKey(cleanSymbol);

        try {
            MarketPriceDto cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                log.trace("[Redis Cache HIT] '{}' önbellekten getirildi -> Fiyat: {}", cleanSymbol, cached.getCurrentPrice());
                return Optional.of(cached);
            }
            log.trace("[Redis Cache MISS] '{}' önbellekte bulunamadı veya süresi doldu.", cleanSymbol);
        } catch (Exception e) {
            log.warn("[Redis Cache] Okuma hatası (Key: '{}'): {}", key, e.getMessage());
        }

        return Optional.empty();
    }

    public Map<String, MarketPriceDto> getPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Collections.emptyMap();
        }

        List<String> cleanSymbols = symbols.stream()
                .filter(Objects::nonNull)
                .map(this::normalizeSymbol)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();

        List<String> keys = cleanSymbols.stream()
                .map(this::buildKey)
                .toList();

        Map<String, MarketPriceDto> resultMap = new HashMap<>();

        try {
            List<MarketPriceDto> values = redisTemplate.opsForValue().multiGet(keys);

            if (values != null) {
                for (int i = 0; i < cleanSymbols.size(); i++) {
                    MarketPriceDto dto = values.get(i);
                    if (dto != null) {
                        resultMap.put(cleanSymbols.get(i), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[Redis Cache] Çoklu okuma hatası (multiGet): {}", e.getMessage());
        }

        return resultMap;
    }

    public boolean hasPrice(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return false;
        }

        try {
            Boolean exists = redisTemplate.hasKey(buildKey(normalizeSymbol(symbol)));
            return Boolean.TRUE.equals(exists);
        } catch (Exception e) {
            log.warn("[Redis Cache] hasKey sorgusu başarısız: {}", e.getMessage());
            return false;
        }
    }

    public Long getRemainingTtlSeconds(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return -2L;
        }

        try {
            return redisTemplate.getExpire(buildKey(normalizeSymbol(symbol)), java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("[Redis Cache] getExpire hatası: {}", e.getMessage());
            return -2L;
        }
    }

    public void evictPrice(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return;
        }

        try {
            redisTemplate.delete(buildKey(normalizeSymbol(symbol)));
            log.debug("[Redis Cache] Önbellek silindi: '{}'", symbol);
        } catch (Exception e) {
            log.warn("[Redis Cache] Silme hatası: {}", e.getMessage());
        }
    }

    public String normalizeSymbol(String symbol) {
        if (symbol == null) return "";
        String s = symbol.trim().toUpperCase(Locale.ROOT);
        if (s.endsWith(".IS")) {
            s = s.substring(0, s.length() - 3);
        }
        if (s.endsWith("=X")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    public String buildKey(String symbol) {
        return PRICE_KEY_PREFIX + normalizeSymbol(symbol);
    }

    private boolean isRepoSymbol(String symbol) {
        return "REPO".equalsIgnoreCase(symbol) 
                || "FAIZ".equalsIgnoreCase(symbol) 
                || "TRY_REPO".equalsIgnoreCase(symbol)
                || "OVERNIGHT".equalsIgnoreCase(symbol);
    }
}
