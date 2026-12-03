package com.fonmap.application.service.drift;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sabah ağırlık kayması kalibrasyonunun ilgili işlem günü için tamamlanıp tamamlanmadığını
 * bellek içi referans ve Redis üzerinden çift katmanlı izler.
 */
@Component
@Slf4j
public class WeightDriftExecutionTracker {

    private static final String REDIS_KEY = "fonmap:drift:last_run_date";

    private final AtomicReference<LocalDate> memoryLastRunDate = new AtomicReference<>(null);
    private final RedisTemplate<String, Object> redisTemplate;

    public WeightDriftExecutionTracker(
            @Autowired(required = false) @Qualifier("genericRedisTemplate") RedisTemplate<String, Object> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Belirtilen tarih için ağırlık kalibrasyonunun daha önce tamamlanıp tamamlanmadığını döner.
     */
    public boolean isCalibratedForDate(LocalDate date) {
        if (date == null) {
            return false;
        }

        LocalDate inMemory = memoryLastRunDate.get();
        if (date.equals(inMemory)) {
            return true;
        }

        if (redisTemplate != null) {
            try {
                Object redisVal = redisTemplate.opsForValue().get(REDIS_KEY);
                if (redisVal != null && date.toString().equals(redisVal.toString())) {
                    memoryLastRunDate.set(date);
                    return true;
                }
            } catch (Exception e) {
                log.warn("[WeightDriftExecutionTracker] Redis durum okuma hatası, bellek baz alınıyor: {}", e.getMessage());
            }
        }

        return false;
    }

    /**
     * Belirtilen tarih için ağırlık kalibrasyonunun tamamlandığını bellek ve Redis'te işaretler.
     */
    public void markCalibrated(LocalDate date) {
        if (date == null) {
            return;
        }

        memoryLastRunDate.set(date);

        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(REDIS_KEY, date.toString(), java.time.Duration.ofHours(36));
                log.debug("[WeightDriftExecutionTracker] Tarih Redis'e mühürlendi: {}", date);
            } catch (Exception e) {
                log.warn("[WeightDriftExecutionTracker] Redis mühürleme hatası: {}", e.getMessage());
            }
        }
    }
}
