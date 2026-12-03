package com.fonmap.api.scheduler;

import com.fonmap.api.controller.EstimateController;
import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.application.service.calculation.dto.FundEstimateDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.MarketHoliday;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.service.PriceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * BIST seans saatlerinde (10:00-18:11, yarım günlerde 13:11) dakikada bir tüm aktif fonların
 * canlı getiri tahminlerini hesaplayıp controller önbelleğini yenileyen zamanlayıcı.
 */
@Component
@Slf4j
public class LiveEstimateScheduler {

    private static final LocalTime MARKET_OPEN = LocalTime.of(10, 0);
    private static final LocalTime MARKET_CLOSE = LocalTime.of(18, 11);
    private static final LocalTime HALF_DAY_MARKET_CLOSE = LocalTime.of(13, 11);
    private static final LocalTime CANARY_CHECK_TIME = LocalTime.of(10, 5);
    private static final ZoneId ZONE_ISTANBUL = ZoneId.of("Europe/Istanbul");

    private final FundRepository fundRepository;
    private final ReturnCalculationService returnCalculationService;
    private final MarketHolidayRepository marketHolidayRepository;
    private final PriceService priceService;
    private final EstimateController estimateController;
    private final Clock clock;

    @Autowired
    public LiveEstimateScheduler(
            FundRepository fundRepository,
            ReturnCalculationService returnCalculationService,
            MarketHolidayRepository marketHolidayRepository,
            PriceService priceService,
            @Lazy EstimateController estimateController,
            @Autowired(required = false) Clock clock) {
        this.fundRepository = fundRepository;
        this.returnCalculationService = returnCalculationService;
        this.marketHolidayRepository = marketHolidayRepository;
        this.priceService = priceService;
        this.estimateController = estimateController;
        this.clock = clock != null ? clock : Clock.system(ZONE_ISTANBUL);
    }

    @Scheduled(cron = "0 * 10-18 * * MON-FRI", zone = "Europe/Istanbul")
    public void runLiveEstimates() {
        LocalDate today = LocalDate.now(clock);
        LocalTime now = LocalTime.now(clock);

        Optional<MarketHoliday> holidayOpt = marketHolidayRepository.findByHolidayDate(today);
        LocalTime effectiveClose = MARKET_CLOSE;
        if (holidayOpt.isPresent()) {
            if (!Boolean.TRUE.equals(holidayOpt.get().getIsHalfDay())) {
                log.info("[LiveEstimateScheduler] Bugün ({}) tam gün resmi borsa tatili. Pas geçiliyor.", today);
                return;
            }
            effectiveClose = HALF_DAY_MARKET_CLOSE;
        }

        if (now.isBefore(MARKET_OPEN) || now.isAfter(effectiveClose)) {
            log.debug("[LiveEstimateScheduler] Borsa seansı kapalı (Şu an: {} | Kapanış: {}). Pas geçiliyor.",
                    now, effectiveClose);
            return;
        }

        // 10:05 sonrasında lokomotif hisselerde hareket yoksa (piyasa kapalı/tatil) turu atla
        if (now.isAfter(CANARY_CHECK_TIME)) {
            boolean isTrading = priceService.isMarketTradingToday();
            if (!isTrading) {
                log.warn("[LiveEstimateScheduler] Lokomotif hisselerde fiyat hareketi yok, bu dakika pas geçiliyor.");
                return;
            }
        }

        long startTime = System.currentTimeMillis();
        log.info("[PRICE_POLL] [EVENT=MINUTE_CYCLE] [STATUS=STARTING] [TIME={}] Dakikalık canlı tahmin döngüsü başladı.", now);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        int successCount = 0;
        int errorCount = 0;

        for (Fund fund : activeFunds) {
            try {
                FundEstimateDto estimate = returnCalculationService.calculateAndSave(fund.getCode());
                successCount++;

                log.info("[PRICE_POLL] [STATUS=SUCCESS] Fon='{}' | Tahmin={} | Fiyat={} TL | Kapsama={} | Güven={}",
                        fund.getCode(),
                        estimate.getEstimatedReturn(),
                        estimate.getEstimatedPrice(),
                        estimate.getCoverageRatio(),
                        estimate.getConfidenceLevel());

            } catch (IllegalStateException ise) {
                log.debug("[PRICE_POLL] [STATUS=SKIPPED] Fon='{}' aktif snapshot yok: {}",
                        fund.getCode(), ise.getMessage());
            } catch (Exception e) {
                errorCount++;
                log.warn("[PRICE_POLL] [STATUS=FAILED] Fon='{}' tahmin hatası: {}",
                        fund.getCode(), e.getMessage());
            }
        }

        long duration = System.currentTimeMillis() - startTime;
        log.info("[PRICE_POLL] [EVENT=MINUTE_CYCLE] [STATUS=COMPLETED] [TIME={}] Başarılı={}/{}, Hatalı={}, Süre={} ms",
                now, successCount, activeFunds.size(), errorCount, duration);

        try {
            if (estimateController != null) {
                estimateController.invalidateCache();
            }
        } catch (Exception e) {
            log.warn("[LiveEstimateScheduler] Controller önbellek temizleme uyarısı: {}", e.getMessage());
        }
    }
}
