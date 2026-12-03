package com.fonmap.application.service.catchup;

import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.application.service.drift.WeightDriftExecutionTracker;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.application.service.reconciliation.ReconciliationService;
import com.fonmap.application.service.reconciliation.dto.ReconciliationDto;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.ReconciliationResult;
import com.fonmap.domain.enums.ReportStatus;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundReportRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Uygulama açılışında ve fon geri yüklemelerinde kaçırılan KAP raporlarını, TEFAS mutabakatlarını,
 * sabah ağırlık kayması kalibrasyonunu ve bayat canlı tahminleri sırayla telafi eden servis.
 */
@Slf4j
@Service
public class StartupCatchupService {

    private final FundRepository fundRepository;
    private final ReconciliationService reconciliationService;
    private final ReconciliationResultRepository reconciliationResultRepository;
    private final MarketHolidayRepository marketHolidayRepository;
    private final WeightDriftService weightDriftService;
    private final WeightDriftExecutionTracker weightDriftExecutionTracker;
    private final FundReportRepository fundReportRepository;
    private final KapClient kapClient;
    private final PdfImportService pdfImportService;
    private final Clock clock;

    @Autowired(required = false)
    @Lazy
    private ReturnCalculationService returnCalculationService;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;

    @Autowired(required = false)
    private FundSnapshotRepository fundSnapshotRepository;

    @Autowired(required = false)
    private EstimateRunRepository estimateRunRepository;

    private enum KapCrawlOutcome {
        ALREADY_EXISTS,
        NEWLY_IMPORTED,
        SKIPPED_OR_FAILED
    }

    public StartupCatchupService(
            FundRepository fundRepository,
            ReconciliationService reconciliationService,
            ReconciliationResultRepository reconciliationResultRepository,
            MarketHolidayRepository marketHolidayRepository,
            WeightDriftService weightDriftService,
            WeightDriftExecutionTracker weightDriftExecutionTracker,
            FundReportRepository fundReportRepository,
            KapClient kapClient,
            PdfImportService pdfImportService) {
        this(fundRepository, reconciliationService, reconciliationResultRepository,
                marketHolidayRepository, weightDriftService, weightDriftExecutionTracker,
                fundReportRepository, kapClient, pdfImportService,
                Clock.system(ZoneId.of("Europe/Istanbul")));
    }

    @Autowired
    public StartupCatchupService(
            FundRepository fundRepository,
            ReconciliationService reconciliationService,
            ReconciliationResultRepository reconciliationResultRepository,
            MarketHolidayRepository marketHolidayRepository,
            WeightDriftService weightDriftService,
            WeightDriftExecutionTracker weightDriftExecutionTracker,
            FundReportRepository fundReportRepository,
            KapClient kapClient,
            PdfImportService pdfImportService,
            Clock clock) {
        this.fundRepository = fundRepository;
        this.reconciliationService = reconciliationService;
        this.reconciliationResultRepository = reconciliationResultRepository;
        this.marketHolidayRepository = marketHolidayRepository;
        this.weightDriftService = weightDriftService;
        this.weightDriftExecutionTracker = weightDriftExecutionTracker;
        this.fundReportRepository = fundReportRepository;
        this.kapClient = kapClient;
        this.pdfImportService = pdfImportService;
        this.clock = clock != null ? clock : Clock.system(ZoneId.of("Europe/Istanbul"));
    }

    /**
     * Açılışta tüm telafi adımlarını (KAP tarama, TEFAS mutabakat, sabah ağırlık kayması, taze tahmin) izole biçimde çalıştırır.
     */
    public void runFullCatchupSequence() {
        log.info("[StartupCatchup] Sistem açılış durum denetimi ve telafi motoru başlatılıyor...");

        try {
            catchupMissingKapReportsIfMissed();
        } catch (Exception e) {
            log.error("[StartupCatchup] KAP eksik rapor telafisi hata verdi: {}", e.getMessage(), e);
        }

        try {
            catchupMissingReconciliations();
        } catch (Exception e) {
            log.error("[StartupCatchup] TEFAS mutabakat telafisi hata verdi: {}", e.getMessage(), e);
        }

        try {
            catchupMorningWeightDriftIfMissed();
        } catch (Exception e) {
            log.error("[StartupCatchup] Sabah ağırlık kayması telafisi hata verdi: {}", e.getMessage(), e);
        }

        try {
            catchupStaleEstimatesIfNeeded();
        } catch (Exception e) {
            log.error("[StartupCatchup] Güncel tahmin yenileme telafisi hata verdi: {}", e.getMessage(), e);
        }

        log.info("[StartupCatchup] Sistem açılış durum denetimi ve telafisi tamamlandı.");
    }

    private static final int MAX_CATCHUP_DAYS = 15;

    /**
     * Aktif fonların son {@code MAX_CATCHUP_DAYS} gün içindeki eksik doğrulanmış TEFAS mutabakatlarını tamamlar.
     */
    public void catchupMissingReconciliations() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate targetTradingDate = determineLastCompletedTradingDate(now);

        log.info("[Reconciliation] [STATUS=CHECKING] [TARGET_DATE={}] Çok günlük mutabakat açığı ve telafi denetimi başlatılıyor...",
                targetTradingDate);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        int totalReconciledCount = 0;
        int totalAlreadyVerifiedCount = 0;

        for (Fund fund : activeFunds) {
            int verifiedDays = reconcileMissingDaysForFund(fund, targetTradingDate);
            if (verifiedDays < 0) {
                totalAlreadyVerifiedCount++;
            } else {
                totalReconciledCount += verifiedDays;
            }
        }

        log.info("[Reconciliation] [STATUS=SUMMARY] [TARGET_DATE={}] Güncel Fonlar={}, Telafi Edilen Seanslar={}",
                targetTradingDate, totalAlreadyVerifiedCount, totalReconciledCount);
    }

    private int reconcileMissingDaysForFund(Fund fund, LocalDate targetTradingDate) {
        Optional<LocalDate> lastVerifiedOpt = reconciliationResultRepository.findLatestVerifiedDateByFundId(fund.getId());

        LocalDate startDate = lastVerifiedOpt
                .map(d -> d.plusDays(1))
                .orElse(targetTradingDate.minusDays(MAX_CATCHUP_DAYS));

        LocalDate minAllowedDate = targetTradingDate.minusDays(MAX_CATCHUP_DAYS);
        if (startDate.isBefore(minAllowedDate)) {
            startDate = minAllowedDate;
        }

        if (startDate.isAfter(targetTradingDate)) {
            log.info("[Reconciliation] [STATUS=SKIPPED] [REASON=ALREADY_UP_TO_DATE] [TARGET_DATE={}] Fon='{}' mutabakatları güncel.",
                    targetTradingDate, fund.getCode());
            return -1;
        }

        log.info("[Reconciliation] [STATUS=GAP_DETECTED] Fon='{}' için [{} -> {}] tarih aralığında telafi döngüsü yürütülüyor...",
                fund.getCode(), startDate, targetTradingDate);

        int reconciled = 0;
        for (LocalDate curDate = startDate; !curDate.isAfter(targetTradingDate); curDate = curDate.plusDays(1)) {
            if (isNonTradingDay(curDate)) {
                continue;
            }

            Optional<ReconciliationResult> existing = reconciliationResultRepository.findByFundIdAndDateWithFund(
                    fund.getId(), curDate);

            if (existing.isPresent() && Boolean.TRUE.equals(existing.get().getIsVerified())) {
                continue;
            }

            try {
                ReconciliationDto result = reconciliationService.reconcileFund(fund.getCode(), curDate);
                if (result.isVerified()) {
                    reconciled++;
                    log.info("[Reconciliation] [STATUS=SUCCESS] [TYPE=CATCHUP] [DATE={}] Fon='{}' mutabakatı mühürlendi.",
                            curDate, fund.getCode());
                } else {
                    log.info("[Reconciliation] [STATUS=PENDING] [DATE={}] Fon='{}' için TEFAS henüz resmi fiyat açıklamamış.",
                            curDate, fund.getCode());
                }
            } catch (Exception e) {
                log.warn("[Reconciliation] [STATUS=FAILED] [DATE={}] Fon='{}' telafi hatası: {}",
                        curDate, fund.getCode(), e.getMessage());
            }
        }
        return reconciled;
    }

    /**
     * Saat 09:50 sonrası işlem günlerinde sabah ağırlık kayması henüz mühürlenmemişse eksik fonları kalibre eder.
     */
    public void catchupMorningWeightDriftIfMissed() {
        LocalDate today = LocalDate.now(clock);

        if (LocalTime.now(clock).isBefore(LocalTime.of(9, 50))) {
            log.info("[WeightDrift] [STATUS=SKIPPED] [REASON=BEFORE_SCHEDULE] [DATE={}] Saat 09:50'den önce açılış ağırlık kayması telafisi çalıştırılmaz.", today);
            return;
        }

        if (isNonTradingDay(today)) {
            log.info("[WeightDrift] [STATUS=SKIPPED] [REASON=NON_TRADING_DAY] [DATE={}] Bugün işlem günü değildir (Tatil/Hafta sonu).", today);
            return;
        }

        if (weightDriftExecutionTracker.isCalibratedForDate(today)) {
            log.info("[WeightDrift] [STATUS=SKIPPED] [REASON=ALREADY_CALIBRATED] [DATE={}] Bugünün açılış ağırlık kayması zaten icra edilmiş.",
                    today);
            return;
        }

        long startTime = System.currentTimeMillis();
        log.info("[WeightDrift] [STATUS=TRIGGERED] [REASON=MISSED_SCHEDULE] [DATE={}] Startup Catch-up ağırlıkları kalibre ediyor...",
                today);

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
                List<DriftedHoldingDto> driftedHoldings = weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot(fund.getCode(), today);
                if (driftedHoldings != null && !driftedHoldings.isEmpty()) {
                    processedFunds++;
                    log.info("[WeightDrift] [STATUS=SUCCESS] [TYPE=CATCHUP] Fon='{}' | {} varlık kalibre edildi.",
                            fund.getCode(), driftedHoldings.size());
                }
            } catch (Exception e) {
                failedFunds++;
                log.warn("[WeightDrift] [STATUS=FAILED] [TYPE=CATCHUP] Fon='{}' ağırlık kalibrasyon hatası: {}",
                        fund.getCode(), e.getMessage());
            }
        }

        if (failedFunds == 0 && (processedFunds + alreadyCalibratedFunds) > 0) {
            weightDriftExecutionTracker.markCalibrated(today);
        } else if (failedFunds > 0) {
            log.warn("[WeightDrift] [STATUS=PARTIAL] [TYPE=CATCHUP] [DATE={}] {} fon hata aldığı için gün mühürlenmedi; eksik fonlar sonraki açılışta tekrar denenecek.",
                    today, failedFunds);
        }

        long duration = System.currentTimeMillis() - startTime;
        log.info("[WeightDrift] [STATUS=SUMMARY] [TYPE=CATCHUP] [DATE={}] Yeni={}, ZatenKalibre={}, Hatalı={} (Süre: {} ms).",
                today, processedFunds, alreadyCalibratedFunds, failedFunds, duration);
    }

    /**
     * Uygulama açılışında bugüne ait veya aktif snapshot ile uyumlu tahmini olmayan fonları
     * son kapanış fiyatlarıyla bir kez yeniden hesaplar.
     */
    public void catchupStaleEstimatesIfNeeded() {
        if (returnCalculationService == null || estimateRunRepository == null || fundSnapshotRepository == null) {
            return;
        }

        LocalDate today = LocalDate.now(clock);
        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        if (activeFunds.isEmpty()) {
            return;
        }

        Map<UUID, FundSnapshot> latestSnapshotByFundId = loadLatestSnapshotsByFundId();
        Map<UUID, EstimateRun> latestRunByFundId = estimateRunRepository.findLatestEstimateRunsForActiveFunds()
                .stream()
                .filter(r -> r.getFund() != null && r.getFund().getId() != null)
                .collect(Collectors.toMap(
                        r -> r.getFund().getId(),
                        Function.identity(),
                        (a, b) -> a));

        int alreadyFresh = 0;
        int refreshed = 0;
        int skippedNoSnapshot = 0;

        for (Fund fund : activeFunds) {
            FundSnapshot latestSnap = latestSnapshotByFundId.get(fund.getId());
            if (latestSnap == null) {
                skippedNoSnapshot++;
                continue;
            }

            EstimateRun lastRun = latestRunByFundId.get(fund.getId());
            boolean isFresh = lastRun != null
                    && lastRun.getCalculatedAt() != null
                    && !lastRun.getCalculatedAt().toLocalDate().isBefore(today)
                    && lastRun.getSnapshot() != null
                    && Objects.equals(lastRun.getSnapshot().getId(), latestSnap.getId());

            if (isFresh) {
                alreadyFresh++;
                continue;
            }

            try {
                returnCalculationService.calculateAndSave(fund.getCode());
                refreshed++;
                if (eventPublisher != null) {
                    eventPublisher.publishEvent(new FundStateChangedEvent(fund.getCode(), "STARTUP_ESTIMATE_REFRESHED"));
                }
            } catch (Exception e) {
                log.warn("[StartupCatchup] Fon '{}' güncel tahmin yenilemesi başarısız: {}", fund.getCode(), e.getMessage());
            }
        }

        log.info("[StartupCatchup] Tahmin güncellik telafisi tamamlandı (Tarih={}): Güncel={}, Yenilenen={}, SnapshotYok={}",
                today, alreadyFresh, refreshed, skippedNoSnapshot);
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

    public LocalDate determineLastCompletedTradingDate(LocalDateTime now) {
        LocalDate date = now.getHour() >= 23 ? now.toLocalDate() : now.toLocalDate().minusDays(1);
        while (isNonTradingDay(date)) {
            date = date.minusDays(1);
        }
        return date;
    }

    private boolean isNonTradingDay(LocalDate date) {
        if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return true;
        }
        return marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(date);
    }

    public void catchupMissingKapReportsIfMissed() {
        crawlAndImportMissingKapReports("CATCHUP");
    }

    /**
     * Hedef döneme (bir önceki ay sonu) ait PARSED raporu olmayan aktif fonları KAP'ta tarar ve indirir.
     */
    public int crawlAndImportMissingKapReports(String executionType) {
        LocalDate today = LocalDate.now(clock);
        LocalDate lastMonthEnd = today.withDayOfMonth(1).minusDays(1);
        LocalDate monthStart = lastMonthEnd.withDayOfMonth(1);

        log.info("[KAP_DISCOVERY] [STATUS=CHECKING] [EXECUTION={}] [TARGET_PERIOD={}..{}] KAP portföy raporu taraması başlatıldı...",
                executionType, monthStart, lastMonthEnd);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        int alreadyExistingCount = 0;
        int newlyImported = 0;

        for (Fund fund : activeFunds) {
            KapCrawlOutcome outcome = crawlMissingKapReportForFund(fund, monthStart, lastMonthEnd, executionType);
            if (outcome == KapCrawlOutcome.ALREADY_EXISTS) {
                alreadyExistingCount++;
            } else if (outcome == KapCrawlOutcome.NEWLY_IMPORTED) {
                newlyImported++;
            }
        }

        log.info("[KAP_DISCOVERY] [STATUS=SUMMARY] [EXECUTION={}] KAP taraması tamamlandı: Mevcut={}, Yeni İndirilen={}",
                executionType, alreadyExistingCount, newlyImported);
        return newlyImported;
    }

    private KapCrawlOutcome crawlMissingKapReportForFund(
            Fund fund,
            LocalDate monthStart,
            LocalDate lastMonthEnd,
            String executionType) {

        boolean alreadyHasTargetMonth = fundReportRepository.existsByFundIdAndStatusAndReportDateBetween(
                fund.getId(), ReportStatus.PARSED, monthStart, lastMonthEnd);
        if (alreadyHasTargetMonth) {
            log.debug("[KAP_DISCOVERY] [STATUS=SKIPPED] [REASON=ALREADY_EXISTS] Fon='{}' {} dönemi raporu zaten mevcut.",
                    fund.getCode(), lastMonthEnd);
            return KapCrawlOutcome.ALREADY_EXISTS;
        }

        log.info("[KAP_DISCOVERY] [STATUS=SEARCHING] [EXECUTION={}] Fon='{}' için {} dönemi raporu KAP'ta taranıyor...",
                executionType, fund.getCode(), lastMonthEnd);

        try {
            KapPdfDto pdfDto = kapClient.fetchPdf(fund.getCode(), fund.getManager(), null, fund.getTitle());
            if (pdfDto != null && !pdfDto.isEmpty()) {
                String effectivePdfUrl = (pdfDto.getPdfUrl() != null && !pdfDto.getPdfUrl().isBlank())
                        ? pdfDto.getPdfUrl()
                        : pdfDto.getSource();
                LocalDateTime effectivePublishDate = pdfDto.getPublishDate() != null
                        ? pdfDto.getPublishDate()
                        : LocalDateTime.now(clock);

                PdfImportService.PdfImportResult result = pdfImportService.importPdfReportWithResult(
                        pdfDto.getContent(),
                        fund.getCode(),
                        effectivePdfUrl,
                        pdfDto.getSha256Hash(),
                        effectivePublishDate,
                        pdfDto.getDisclosurePeriodDate());

                if (!result.alreadyImported()) {
                    log.info("[KAP_DISCOVERY] [STATUS=SUCCESS] [EXECUTION={}] Fon='{}' yeni raporu içe aktarıldı (Tarih={}, TNV={}).",
                            executionType, fund.getCode(), result.snapshot().getSnapshotDate(), result.snapshot().getTotalNetAssetValue());
                    return KapCrawlOutcome.NEWLY_IMPORTED;
                }
                log.info("[KAP_DISCOVERY] [STATUS=SKIPPED] [REASON=SHA_MATCH] Fon='{}' KAP'taki son raporu (Tarih={}) zaten kayıtlı.",
                        fund.getCode(), result.snapshot().getSnapshotDate());
            }
        } catch (Exception e) {
            log.warn("[KAP_DISCOVERY] [STATUS=FAILED] [EXECUTION={}] Fon='{}' KAP raporu indirilemedi/işlenemedi: {}",
                    executionType, fund.getCode(), e.getMessage());
        }
        return KapCrawlOutcome.SKIPPED_OR_FAILED;
    }

    /**
     * Arşivden geri yüklenen tek bir fon için sırasıyla KAP raporu, bugünkü ağırlık kayması,
     * taze canlı tahmin (+ önbellek temizliği) ve son 15 günlük TEFAS mutabakatını telafi eder.
     */
    public void runSingleFundRestoreCatchup(String fundCode) {
        if (fundCode == null || fundCode.isBlank()) {
            return;
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        Optional<Fund> fundOpt = fundRepository.findActiveByCode(normalizedCode);
        if (fundOpt.isEmpty()) {
            log.warn("[RestoreCatchup] Aktif fon bulunamadı, telafi atlandı: '{}'", normalizedCode);
            return;
        }

        Fund fund = fundOpt.get();
        LocalDate today = LocalDate.now(clock);
        log.info("[RestoreCatchup] Geri yüklenen fon '{}' için arka plan telafisi başlatıldı.", normalizedCode);

        try {
            LocalDate lastMonthEnd = today.withDayOfMonth(1).minusDays(1);
            crawlMissingKapReportForFund(fund, lastMonthEnd.withDayOfMonth(1), lastMonthEnd, "RESTORE_CATCHUP");
        } catch (Exception e) {
            log.warn("[RestoreCatchup] Fon '{}' eksik KAP raporu telafisi uyarısı: {}", normalizedCode, e.getMessage());
        }

        try {
            if (!isNonTradingDay(today)) {
                weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot(normalizedCode, today);
            }
        } catch (Exception e) {
            log.warn("[RestoreCatchup] Fon '{}' ağırlık kayması telafisi uyarısı: {}", normalizedCode, e.getMessage());
        }

        try {
            if (returnCalculationService != null) {
                returnCalculationService.calculateAndSave(normalizedCode);
            }
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new FundStateChangedEvent(normalizedCode, "RESTORE_CATCHUP_COMPLETED"));
            }
        } catch (Exception e) {
            log.warn("[RestoreCatchup] Fon '{}' anlık tahmin/önbellek telafisi uyarısı: {}", normalizedCode, e.getMessage());
        }

        try {
            LocalDate targetTradingDate = determineLastCompletedTradingDate(LocalDateTime.now(clock));
            reconcileMissingDaysForFund(fund, targetTradingDate);
        } catch (Exception e) {
            log.warn("[RestoreCatchup] Fon '{}' TEFAS mutabakat telafisi uyarısı: {}", normalizedCode, e.getMessage());
        }

        log.info("[RestoreCatchup] Fon '{}' için arka plan telafisi tamamlandı.", normalizedCode);
    }
}
