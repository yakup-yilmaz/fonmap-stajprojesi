package com.fonmap.api.scheduler;

import com.fonmap.application.service.drift.WeightDriftExecutionTracker;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Her iş günü seans açılışından önce (09:50) tüm aktif fonların portföy ağırlıklarını
 * önceki kapanış fiyatlarına göre kalibre edip günü takipçide mühürleyen zamanlayıcı.
 */
@Component
@Slf4j
public class MorningWeightDriftScheduler {

    private static final ZoneId ZONE_ISTANBUL = ZoneId.of("Europe/Istanbul");

    private final FundRepository fundRepository;
    private final WeightDriftService weightDriftService;
    private final MarketHolidayRepository marketHolidayRepository;
    private final WeightDriftExecutionTracker weightDriftExecutionTracker;
    private final Clock clock;

    @Autowired(required = false)
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;

    @Autowired(required = false)
    private FundSnapshotRepository fundSnapshotRepository;

    @Autowired
    public MorningWeightDriftScheduler(
            FundRepository fundRepository,
            WeightDriftService weightDriftService,
            MarketHolidayRepository marketHolidayRepository,
            WeightDriftExecutionTracker weightDriftExecutionTracker,
            @Autowired(required = false) Clock clock) {
        this.fundRepository = fundRepository;
        this.weightDriftService = weightDriftService;
        this.marketHolidayRepository = marketHolidayRepository;
        this.weightDriftExecutionTracker = weightDriftExecutionTracker;
        this.clock = clock != null ? clock : Clock.system(ZONE_ISTANBUL);
    }

    @Scheduled(cron = "0 50 9 * * MON-FRI", zone = "Europe/Istanbul")
    public void runMorningWeightDrift() {
        LocalDate today = LocalDate.now(clock);

        if (marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(today)) {
            log.info("[WeightDrift] [STATUS=SKIPPED] [REASON=FULL_HOLIDAY] [DATE={}] Tam gün borsa tatili, atlanıyor.", today);
            return;
        }

        long startTime = System.currentTimeMillis();
        log.info("[WeightDrift] [STATUS=STARTING] [DATE={}] Sabah 09:50 ağırlık kalibrasyonu başladı.", today);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        if (activeFunds.isEmpty()) {
            log.info("[WeightDrift] [STATUS=SKIPPED] [REASON=NO_ACTIVE_FUNDS] [DATE={}] Aktif fon bulunamadı.", today);
            return;
        }

        Map<UUID, FundSnapshot> latestSnapshotByFundId = loadLatestSnapshotsByFundId();
        int processedFunds = 0;
        int alreadyCalibratedFunds = 0;
        int failedFunds = 0;

        for (Fund fund : activeFunds) {
            try {
                if (isFundCalibratedForDate(fund, latestSnapshotByFundId, today)) {
                    alreadyCalibratedFunds++;
                    continue;
                }
                List<DriftedHoldingDto> driftedHoldings =
                        weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot(fund.getCode(), today);
                if (driftedHoldings != null && !driftedHoldings.isEmpty()) {
                    processedFunds++;
                }
            } catch (Exception e) {
                failedFunds++;
                log.warn("[WeightDrift] [STATUS=FAILED] Fon='{}' ağırlık kalibrasyon hatası: {}",
                        fund.getCode(), e.getMessage());
            }
        }

        if (failedFunds == 0 && (processedFunds + alreadyCalibratedFunds) > 0) {
            weightDriftExecutionTracker.markCalibrated(today);
        } else if (failedFunds > 0) {
            log.warn("[WeightDrift] [STATUS=PARTIAL] [DATE={}] {} fon hata aldığı için tarih mühürlenmedi.",
                    today, failedFunds);
        } else {
            log.warn("[WeightDrift] [STATUS=WARN] [DATE={}] Hiçbir fon kalibre edilemedi; tarih mühürlenmedi.", today);
        }

        long duration = System.currentTimeMillis() - startTime;
        log.info("[WeightDrift] [STATUS=COMPLETED] [DATE={}] Yeni={}, ZatenKalibre={}, Hatalı={} (Süre: {} ms).",
                today, processedFunds, alreadyCalibratedFunds, failedFunds, duration);
    }

    private Map<UUID, FundSnapshot> loadLatestSnapshotsByFundId() {
        if (fundSnapshotRepository == null) {
            return Map.of();
        }
        return fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()
                .stream()
                .filter(s -> s.getFund() != null && s.getFund().getId() != null)
                .collect(Collectors.toMap(
                        s -> s.getFund().getId(),
                        Function.identity(),
                        (a, b) -> (a.getCreatedAt() != null && b.getCreatedAt() != null
                                && b.getCreatedAt().isAfter(a.getCreatedAt())) ? b : a));
    }

    private boolean isFundCalibratedForDate(
            Fund fund, Map<UUID, FundSnapshot> latestSnapshotByFundId, LocalDate today) {
        if (dailyHoldingDriftRepository == null || fund == null || fund.getId() == null) {
            return false;
        }
        FundSnapshot latestSnap = latestSnapshotByFundId.get(fund.getId());
        if (latestSnap != null && latestSnap.getId() != null) {
            return dailyHoldingDriftRepository.existsBySnapshotIdAndDriftDate(latestSnap.getId(), today);
        }
        return dailyHoldingDriftRepository.existsByFundIdAndDriftDate(fund.getId(), today);
    }
}
