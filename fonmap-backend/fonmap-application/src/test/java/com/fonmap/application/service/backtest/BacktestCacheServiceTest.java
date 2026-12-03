package com.fonmap.application.service.backtest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisKeyCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BacktestCacheServiceTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    private BacktestCacheService cacheService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
    }

    @Test
    @DisplayName("L1 Bellek İçi Önbellek: Redis olmadan da RAM üzerinden çalışmalı")
    void testInMemoryFallbackWithoutRedis() {
        cacheService = new BacktestCacheService(null);

        LocalDate start = LocalDate.of(2026, 8, 1);
        LocalDate end = LocalDate.of(2026, 9, 30);
        BacktestReportDto report = BacktestReportDto.builder()
                .fundCode("THF")
                .fundTitle("Tera Portföy Hisse Senedi")
                .startDate(start)
                .endDate(end)
                .totalDaysTested(42)
                .meanAbsoluteError(new BigDecimal("0.0012"))
                .directionalAccuracy(new BigDecimal("100.0"))
                .status("SUCCESS")
                .build();

        cacheService.put("THF", start, end, report);

        Optional<BacktestReportDto> result = cacheService.get("THF", start, end);
        assertTrue(result.isPresent());
        assertEquals("THF", result.get().getFundCode());
        assertEquals(42, result.get().getTotalDaysTested());
    }

    @Test
    @DisplayName("Özel dar tarih aralığı (startDate != null) :latest önbelleğini ezmemeli")
    void testCustomStartDateDoesNotOverwriteLatestKey() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneId.of("Europe/Istanbul"));
        cacheService = new BacktestCacheService(null, fixedClock);

        LocalDate today = LocalDate.of(2026, 12, 1);
        BacktestReportDto fullReport = BacktestReportDto.builder().fundCode("TTE").totalDaysTested(60).status("SUCCESS").build();
        BacktestReportDto narrowReport = BacktestReportDto.builder().fundCode("TTE").totalDaysTested(5).status("INSUFFICIENT_HISTORY").build();

        cacheService.put("TTE", null, null, fullReport);
        cacheService.put("TTE", today.minusDays(5), today, narrowReport);

        Optional<BacktestReportDto> latest = cacheService.get("TTE", null, null);
        assertTrue(latest.isPresent());
        assertEquals(60, latest.get().getTotalDaysTested());
    }

    @Test
    @DisplayName("L2 Redis Entegrasyonu: Rapor JSON olarak Redis'ten okunabilmeli")
    void testRedisIntegration_PutAndGet() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        cacheService = new BacktestCacheService(redisTemplate);

        LocalDate start = LocalDate.of(2026, 9, 1);
        LocalDate end = LocalDate.of(2026, 9, 22);
        BacktestReportDto report = BacktestReportDto.builder()
                .fundCode("TTE")
                .fundTitle("İş Portföy BIST Teknoloji")
                .startDate(start)
                .endDate(end)
                .totalDaysTested(16)
                .status("SUCCESS")
                .build();

        String json = objectMapper.writeValueAsString(report);
        when(valueOperations.get(eq("fonmap:backtest:TTE:2026-09-01:2026-09-22"))).thenReturn(json);

        Optional<BacktestReportDto> cached = cacheService.get("TTE", start, end);
        assertTrue(cached.isPresent());
        assertEquals("TTE", cached.get().getFundCode());
        assertEquals(16, cached.get().getTotalDaysTested());
    }

    @Test
    @DisplayName("Eviction: Redis'i kilitleyen KEYS yerine SCAN ile fona ait anahtarları temizlemeli")
    @SuppressWarnings("unchecked")
    void testEvictClearsCacheUsingScan() {
        RedisConnection connection = mock(RedisConnection.class);
        RedisKeyCommands keyCommands = mock(RedisKeyCommands.class);
        Cursor<byte[]> cursor = mock(Cursor.class);

        when(connection.keyCommands()).thenReturn(keyCommands);
        when(keyCommands.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, true, false);
        when(cursor.next()).thenReturn(
                "fonmap:backtest:DFI:latest".getBytes(StandardCharsets.UTF_8),
                "fonmap:backtest:DFI:2026-09-01:2026-09-30".getBytes(StandardCharsets.UTF_8)
        );
        when(redisTemplate.execute(any(RedisCallback.class))).thenAnswer(inv -> {
            RedisCallback<?> cb = inv.getArgument(0);
            return cb.doInRedis(connection);
        });

        cacheService = new BacktestCacheService(redisTemplate);
        cacheService.evict("DFI");

        verify(redisTemplate, never()).keys(anyString());
        verify(redisTemplate, times(1)).delete(eq(Set.of(
                "fonmap:backtest:DFI:latest",
                "fonmap:backtest:DFI:2026-09-01:2026-09-30"
        )));
    }

    @Test
    @DisplayName("Çökme Koruması: Redis hata verirse boş Optional dönmeli")
    void testGracefulDegradationOnRedisError() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenThrow(new RuntimeException("Redis connection timeout"));

        cacheService = new BacktestCacheService(redisTemplate);

        assertDoesNotThrow(() -> {
            Optional<BacktestReportDto> result = cacheService.get("KHA", LocalDate.now().minusDays(30), LocalDate.now());
            assertTrue(result.isEmpty());
        });
    }
}
