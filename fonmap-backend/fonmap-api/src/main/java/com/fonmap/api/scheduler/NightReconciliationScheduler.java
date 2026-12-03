package com.fonmap.api.scheduler;

import com.fonmap.application.service.reconciliation.ReconciliationService;
import com.fonmap.application.service.reconciliation.dto.ReconciliationDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.ReconciliationResult;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Seans sonrası gece saatlerinde (23:00-02:45 arası 15 dakikada bir) ve sabah 08:30'da
 * kesinleşen TEFAS fiyatlarıyla gün sonu mutabakatlarını tamamlayan zamanlayıcı.
 */
@Component
@Slf4j
public class NightReconciliationScheduler {

    private static final ZoneId ZONE_ISTANBUL = ZoneId.of("Europe/Istanbul");

    private final FundRepository fundRepository;
    private final ReconciliationService reconciliationService;
    private final ReconciliationResultRepository reconciliationResultRepository;
    private final MarketHolidayRepository marketHolidayRepository;
    private final Clock clock;

    @Autowired
    public NightReconciliationScheduler(
            FundRepository fundRepository,
            ReconciliationService reconciliationService,
            ReconciliationResultRepository reconciliationResultRepository,
            MarketHolidayRepository marketHolidayRepository,
            @Autowired(required = false) Clock clock) {
        this.fundRepository = fundRepository;
        this.reconciliationService = reconciliationService;
        this.reconciliationResultRepository = reconciliationResultRepository;
        this.marketHolidayRepository = marketHolidayRepository;
        this.clock = clock != null ? clock : Clock.system(ZONE_ISTANBUL);
    }

    /**
     * Gece 23:00-02:45 aralığında 15 dakikada bir henüz doğrulanmamış fonlar için TEFAS mutabakatı dener.
     */
    @Scheduled(cron = "0 0/15 23,0,1,2 * * *", zone = "Europe/Istanbul")
    public void runNightReconciliationLoop() {
        LocalDateTime now = LocalDateTime.now(clock);
        if (now.getHour() < 20 && isNonTradingDay(now.toLocalDate().minusDays(1))) {
            log.debug("[NightReconciliationScheduler] Gece yarisi sonrasi onceki gun ({}) islem gunu degildi, atlaniyor.",
                    now.toLocalDate().minusDays(1));
            return;
        }
        LocalDate targetTradingDate = determineTargetTradingDate(now);

        if (isNonTradingDay(targetTradingDate)) {
            log.debug("[NightReconciliationScheduler] Hedef tarih ({}) işlem günü değil. Pas geçiliyor.", targetTradingDate);
            return;
        }

        executeReconciliationForDate(targetTradingDate, "GECE PERİYODİK DÖNGÜ");
    }

    /**
     * Yeni seans öncesinde (08:30) önceki işlem gününden bekleyen mutabakatlar için son kontrolü yapar.
     */
    @Scheduled(cron = "0 30 8 * * MON-FRI", zone = "Europe/Istanbul")
    public void runMorningFinalCheck() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate targetTradingDate = determineTargetTradingDate(now);

        if (isNonTradingDay(targetTradingDate)) {
            return;
        }

        log.info("[NightReconciliationScheduler] Sabah seans öncesi son mutabakat kontrolü (Hedef: {})...", targetTradingDate);
        executeReconciliationForDate(targetTradingDate, "SABAH SEANS ÖNCESİ KONTROL");
    }

    public void executeReconciliationForDate(LocalDate targetTradingDate, String executionContext) {
        log.info("[NightReconciliationScheduler] [{}] TEFAS mutabakat kontrolü başladı (Hedef: {})...",
                executionContext, targetTradingDate);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        int alreadyVerifiedCount = 0;
        int newlyVerifiedCount = 0;
        int stillPendingCount = 0;

        for (Fund fund : activeFunds) {
            try {
                Optional<ReconciliationResult> existing = reconciliationResultRepository.findByFundIdAndDateWithFund(
                        fund.getId(), targetTradingDate);

                if (existing.isPresent() && Boolean.TRUE.equals(existing.get().getIsVerified())) {
                    alreadyVerifiedCount++;
                    continue;
                }

                ReconciliationDto result = reconciliationService.reconcileFund(fund.getCode(), targetTradingDate);
                if (result.isVerified()) {
                    newlyVerifiedCount++;
                } else {
                    stillPendingCount++;
                }
            } catch (Exception e) {
                stillPendingCount++;
                log.warn("[NightReconciliationScheduler] Fon '{}' mutabakatında geçici hata: {}",
                        fund.getCode(), e.getMessage());
            }
        }

        log.info("[NightReconciliationScheduler] Sonuç ({}): Doğrulanmış={}, Yeni={}, Bekleyen={}",
                targetTradingDate, alreadyVerifiedCount, newlyVerifiedCount, stillPendingCount);
    }

    public LocalDate determineTargetTradingDate(LocalDateTime now) {
        if (now.getHour() >= 20) {
            return now.toLocalDate();
        }
        LocalDate target = now.toLocalDate().minusDays(1);
        while (isNonTradingDay(target)) {
            target = target.minusDays(1);
        }
        return target;
    }

    private boolean isNonTradingDay(LocalDate date) {
        if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return true;
        }
        return marketHolidayRepository != null && marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(date);
    }
}
