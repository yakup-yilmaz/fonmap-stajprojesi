package com.fonmap.application.service.backtest;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Backtest karnelerini L1 bellek (LRU) ve L2 Redis katmanlarında 24 saat TTL ile önbellekler.
 * Kayan tarihli ({@code :latest}, {@code :now}) anahtarlar gün dönümünde otomatik geçersiz sayılır.
 */
@Slf4j
@Service
public class BacktestCacheService {

    public static final Duration DEFAULT_TTL = Duration.ofHours(24);
    private static final String KEY_PREFIX = "fonmap:backtest:";
    private static final int MAX_MEMORY_ENTRIES = 200;
    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private record CachedBacktestEntry(BacktestReportDto report, Instant expiresAt, LocalDate cachedDate) {
        boolean isExpired(Instant now, LocalDate today, boolean rollingKey) {
            if (now.isAfter(expiresAt)) {
                return true;
            }
            return rollingKey && !cachedDate.equals(today);
        }
    }

    private final Map<String, CachedBacktestEntry> memoryCache =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedBacktestEntry> eldest) {
                    return size() > MAX_MEMORY_ENTRIES;
                }
            });

    @Autowired
    public BacktestCacheService(
            @Autowired(required = false) @Qualifier("genericRedisTemplate") RedisTemplate<String, Object> redisTemplate,
            @Autowired(required = false) Clock clock) {
        this.redisTemplate = redisTemplate;
        this.clock = clock != null ? clock : Clock.system(ISTANBUL_ZONE);
        this.objectMapper = createObjectMapper();
    }

    public BacktestCacheService(RedisTemplate<String, Object> redisTemplate) {
        this(redisTemplate, Clock.system(ISTANBUL_ZONE));
    }

    private ObjectMapper createObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    /**
     * Önce bellek içi LRU önbelleğini, ardından Redis'i sorgulayarak geçerli backtest karnesini döner.
     */
    public Optional<BacktestReportDto> get(String fundCode, LocalDate startDate, LocalDate endDate) {
        if (fundCode == null || fundCode.isBlank()) {
            return Optional.empty();
        }

        String key = buildKey(fundCode, startDate, endDate);
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock);
        boolean rollingKey = key.endsWith(":latest") || key.endsWith(":now");

        CachedBacktestEntry inMemory = memoryCache.get(key);
        if (inMemory != null) {
            if (!inMemory.isExpired(now, today, rollingKey)) {
                return Optional.of(inMemory.report());
            }
            memoryCache.remove(key);
        }

        if (redisTemplate != null) {
            try {
                Object val = redisTemplate.opsForValue().get(key);
                if (val != null) {
                    BacktestReportDto dto = deserialize(val);
                    if (dto != null) {
                        memoryCache.put(key, new CachedBacktestEntry(dto, now.plus(DEFAULT_TTL), today));
                        return Optional.of(dto);
                    }
                }
            } catch (Exception e) {
                log.warn("[BacktestCacheService] Redis okuma hatası (Key='{}'): {}", key, e.getMessage());
            }
        }

        return Optional.empty();
    }

    /**
     * Backtest sonucunu bellek ve Redis'e yazar; açık uçlu güncel sorgularda {@code :latest} anahtarını da günceller.
     */
    public void put(String fundCode, LocalDate startDate, LocalDate endDate, BacktestReportDto report) {
        if (fundCode == null || report == null) {
            return;
        }

        String key = buildKey(fundCode, startDate, endDate);
        Instant expiresAt = clock.instant().plus(DEFAULT_TTL);
        LocalDate today = LocalDate.now(clock);
        CachedBacktestEntry entry = new CachedBacktestEntry(report, expiresAt, today);
        memoryCache.put(key, entry);

        boolean shouldUpdateLatest = startDate == null
                && (endDate == null || endDate.equals(today));
        String latestKey = shouldUpdateLatest ? buildKey(fundCode, null, null) : null;
        if (latestKey != null) {
            memoryCache.put(latestKey, entry);
        }

        if (redisTemplate != null) {
            try {
                String json = objectMapper.writeValueAsString(report);
                redisTemplate.opsForValue().set(key, json, DEFAULT_TTL);

                if (latestKey != null && !latestKey.equals(key)) {
                    redisTemplate.opsForValue().set(latestKey, json, DEFAULT_TTL);
                }
            } catch (Exception e) {
                log.warn("[BacktestCacheService] Redis yazma hatası (Key='{}'): {}", key, e.getMessage());
            }
        }
    }

    /**
     * İlgili fona ait tüm backtest önbellek anahtarlarını bellekten ve Redis SCAN ile kalıcı önbellekten temizler.
     */
    public void evict(String fundCode) {
        if (fundCode == null || fundCode.isBlank()) {
            return;
        }

        String normalized = fundCode.trim().toUpperCase(Locale.ROOT);
        String prefix = KEY_PREFIX + normalized + ":";
        String pattern = prefix + "*";

        synchronized (memoryCache) {
            memoryCache.keySet().removeIf(k -> k.startsWith(prefix));
        }

        if (redisTemplate != null) {
            try {
                Set<String> keysToDelete = new HashSet<>();
                redisTemplate.execute((RedisCallback<Void>) connection -> {
                    ScanOptions options = ScanOptions.scanOptions().match(pattern).count(200).build();
                    try (Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
                        while (cursor.hasNext()) {
                            keysToDelete.add(new String(cursor.next(), StandardCharsets.UTF_8));
                        }
                    }
                    return null;
                });

                if (!keysToDelete.isEmpty()) {
                    redisTemplate.delete(keysToDelete);
                    log.info("[BacktestCacheService] Fon '{}' için {} Redis anahtarı SCAN ile temizlendi.",
                            normalized, keysToDelete.size());
                }
            } catch (Exception e) {
                log.warn("[BacktestCacheService] Redis temizleme hatası (Pattern='{}'): {}", pattern, e.getMessage());
            }
        }
    }

    private String buildKey(String fundCode, LocalDate startDate, LocalDate endDate) {
        String code = fundCode.trim().toUpperCase(Locale.ROOT);
        if (startDate == null && endDate == null) {
            return KEY_PREFIX + code + ":latest";
        }
        String s = (startDate != null) ? startDate.toString() : "all";
        String e = (endDate != null) ? endDate.toString() : "now";
        return KEY_PREFIX + code + ":" + s + ":" + e;
    }

    private BacktestReportDto deserialize(Object val) {
        try {
            if (val instanceof BacktestReportDto dto) {
                return dto;
            }
            if (val instanceof String json) {
                return objectMapper.readValue(json, BacktestReportDto.class);
            }
            if (val instanceof Map<?, ?> map) {
                String json = objectMapper.writeValueAsString(map);
                return objectMapper.readValue(json, BacktestReportDto.class);
            }
        } catch (Exception e) {
            log.trace("[BacktestCacheService] Deserialization hatası: {}", e.getMessage());
        }
        return null;
    }
}
