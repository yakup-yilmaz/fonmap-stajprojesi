package com.fonmap.application.service.backtest;

import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import com.fonmap.application.service.backtest.dto.BatchBacktestResultDto;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.client.HistoricalPriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import com.fonmap.infrastructure.config.PolicyRateProperties;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.service.InstrumentClassificationService;
import com.fonmap.infrastructure.service.PriceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Point-in-time (look-ahead bias'sız) geriye dönük fon tahmin simülasyonu ve ekonometrik doğrulama servisi.
 * Zincir bütünlüğü denetimi (gap/smart clamp), günlük ağırlık kayması yayılımı, kategori bazlı
 * tolerans eşikleri ve MAE/RMSE/kayan pencere istatistiklerini hesaplar.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BacktestService {

    public static final int MIN_REQUIRED_DAYS = 30;
    private static final int FINAL_SCALE = 6;
    private static final int MSE_SCALE = 16;
    private static final BigDecimal MIN_SAFE_NAV_RATIO = new BigDecimal("0.05");
    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private final FundRepository fundRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final HoldingRepository holdingRepository;
    private final TefasClient tefasClient;
    private final PriceService priceService;
    private final WeightDriftService weightDriftService;

    @Autowired(required = false)
    private HistoricalPriceProvider historicalPriceProvider;

    @Autowired(required = false)
    private BacktestCacheService backtestCacheService;

    @Autowired(required = false)
    private InstrumentClassificationService classificationService = new InstrumentClassificationService();

    @Autowired(required = false)
    private PolicyRateProperties policyRateProperties = new PolicyRateProperties();

    @Autowired(required = false)
    private Clock clock = Clock.system(ISTANBUL_ZONE);

    private InstrumentClassificationService classifier() {
        return classificationService != null ? classificationService : new InstrumentClassificationService();
    }

    private BigDecimal effectivePolicyRate() {
        return policyRateProperties != null
                ? policyRateProperties.getEffectivePolicyRate()
                : PolicyRateProperties.DEFAULT_POLICY_RATE;
    }

    private Clock effectiveClock() {
        return clock != null ? clock : Clock.system(ISTANBUL_ZONE);
    }

    public BacktestReportDto runLast60DaysBacktest(String fundCode) {
        LocalDate endDate = LocalDate.now(effectiveClock());
        LocalDate startDate = endDate.minusDays(60);
        return runBacktest(fundCode, startDate, endDate, null);
    }

    public BacktestReportDto runBacktest(String fundCode, LocalDate startDate, LocalDate endDate) {
        return runBacktest(fundCode, startDate, endDate, null);
    }

    /**
     * Önbellekte geçerli backtest karnesi varsa döner; yoksa simülasyonu çalıştırıp önbelleğe yazar.
     */
    public BacktestReportDto getOrRunBacktest(
            String fundCode, LocalDate startDate, LocalDate endDate, boolean forceRefresh) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new IllegalArgumentException("Sistemde '" + normalizedCode + "' kodlu aktif fon bulunamadı!"));

        if (!forceRefresh && backtestCacheService != null) {
            Optional<BacktestReportDto> cached = backtestCacheService.get(normalizedCode, startDate, endDate);
            if (cached.isPresent()) {
                log.info("[BacktestService] Fon '{}' için backtest karnesi önbellekten getirildi.", normalizedCode);
                return cached.get();
            }
        }

        BacktestReportDto report = runBacktest(normalizedCode, startDate, endDate);
        if (backtestCacheService != null && report != null
                && report.getDailyRecords() != null && !report.getDailyRecords().isEmpty()) {
            backtestCacheService.put(normalizedCode, startDate, endDate, report);
        }
        return report;
    }

    public BacktestReportDto getOrRunBacktest(String fundCode, LocalDate startDate, LocalDate endDate) {
        return getOrRunBacktest(fundCode, startDate, endDate, false);
    }

    /**
     * Tüm aktif fonlar için toplu backtest simülasyonunu yürütür ve konsolide başarı özetini döner.
     */
    public BatchBacktestResultDto runAllBacktests(boolean forceRefresh) {
        long start = System.currentTimeMillis();
        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        log.info("[BacktestService] Toplu backtest başlatılıyor: {} aktif fon.", activeFunds.size());

        List<BatchBacktestResultDto.FundBacktestSummary> summaries = new ArrayList<>();
        int successCount = 0;
        int failedCount = 0;

        for (Fund fund : activeFunds) {
            String code = fund.getCode();
            try {
                BacktestReportDto report = getOrRunBacktest(code, null, null, forceRefresh);
                boolean isSuccess = report != null && ("SUCCESS".equalsIgnoreCase(report.getStatus())
                        || "INSUFFICIENT_HISTORY".equalsIgnoreCase(report.getStatus()));
                if (isSuccess) {
                    successCount++;
                } else {
                    failedCount++;
                }

                summaries.add(BatchBacktestResultDto.FundBacktestSummary.builder()
                        .fundCode(code)
                        .fundTitle(fund.getTitle())
                        .status(report != null ? report.getStatus() : "FAILED")
                        .totalDaysTested(report != null ? report.getTotalDaysTested() : 0)
                        .meanAbsoluteError(report != null ? report.getMeanAbsoluteError() : null)
                        .successRate(report != null ? report.getSuccessRate() : null)
                        .chainStatus(report != null && report.getChainStatus() != null
                                ? report.getChainStatus().name()
                                : null)
                        .build());
            } catch (Exception e) {
                log.error("[BacktestService] Fon '{}' toplu backtest hatası: {}", code, e.getMessage(), e);
                failedCount++;
                summaries.add(BatchBacktestResultDto.FundBacktestSummary.builder()
                        .fundCode(code)
                        .fundTitle(fund.getTitle())
                        .status("ERROR")
                        .totalDaysTested(0)
                        .errorMessage(e.getMessage())
                        .build());
            }
        }

        long elapsed = System.currentTimeMillis() - start;
        return BatchBacktestResultDto.builder()
                .totalFunds(activeFunds.size())
                .successfulFunds(successCount)
                .failedFunds(failedCount)
                .executionTimeMs(elapsed)
                .results(summaries)
                .build();
    }

    public BatchBacktestResultDto runAllBacktests() {
        return runAllBacktests(true);
    }

    /**
     * Belirtilen tarih aralığı için point-in-time snapshot geçişleri, kümülatif getiri eğrisi ve
     * MAE/RMSE metrikleriyle tam backtest karnesi üretir.
     */
    public BacktestReportDto runBacktest(
            String fundCode,
            LocalDate startDate,
            LocalDate endDate,
            Map<LocalDate, Map<String, MarketPriceDto>> historicalPriceOverride) {

        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        log.info("[BacktestService] Geriye dönük test başlatılıyor: Fon='{}', Tarih=[{} - {}]",
                normalizedCode, startDate, endDate);

        Fund fund = fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new IllegalArgumentException("Sistemde '" + normalizedCode + "' kodlu fon bulunamadı!"));

        List<FundSnapshot> allSnapshots = fundSnapshotRepository.findAllByFundCodeOrderByDateDesc(normalizedCode);
        if (allSnapshots == null || allSnapshots.isEmpty()) {
            allSnapshots = fundSnapshotRepository.findLatestByFundCode(normalizedCode, PageRequest.of(0, 1));
        }

        LocalDate earliestSnapshotDate = null;
        LocalDate minTestableDate = null;
        LocalDate latestSnapshotDate = null;
        int availableSnapshotCount = 0;

        BacktestReportDto.ChainIntegrityStatus chainStatus = BacktestReportDto.ChainIntegrityStatus.VALID;
        boolean requiresNewerSnapshot = false;
        String integrityWarningMessage = null;
        LocalDate safeSimulationEndDate = null;

        LocalDate today = LocalDate.now(effectiveClock());

        if (allSnapshots != null && !allSnapshots.isEmpty()) {
            availableSnapshotCount = allSnapshots.size();

            List<FundSnapshot> sortedSnaps = new ArrayList<>(allSnapshots);
            sortedSnaps.sort(Comparator.comparing(FundSnapshot::getSnapshotDate));

            FundSnapshot earliest = sortedSnaps.get(0);
            FundSnapshot latest = sortedSnaps.get(sortedSnaps.size() - 1);

            if (earliest.getSnapshotDate() != null) {
                earliestSnapshotDate = earliest.getSnapshotDate();
                minTestableDate = earliestSnapshotDate.plusDays(1);
            }
            if (latest.getSnapshotDate() != null) {
                latestSnapshotDate = latest.getSnapshotDate();
            }

            for (int i = 0; i < sortedSnaps.size() - 1; i++) {
                LocalDate d1 = sortedSnaps.get(i).getSnapshotDate();
                LocalDate d2 = sortedSnaps.get(i + 1).getSnapshotDate();
                if (d1 != null && d2 != null) {
                    long gapDays = ChronoUnit.DAYS.between(d1, d2);
                    if (gapDays > 35) {
                        chainStatus = BacktestReportDto.ChainIntegrityStatus.INTERMEDIATE_GAP_DETECTED;
                        integrityWarningMessage = String.format(
                                "Ara dönem raporu eksik: %s ile %s tarihleri arasında (%d gün) portföy dağılım raporu bulunamadı. Lütfen ara dönemi sisteme yükleyin.",
                                d1, d2, gapDays);
                        log.warn("[BacktestService] Fon '{}': {}", normalizedCode, integrityWarningMessage);
                        break;
                    }
                }
            }

            if (latestSnapshotDate != null) {
                long daysSinceLatest = ChronoUnit.DAYS.between(latestSnapshotDate, today);
                safeSimulationEndDate = latestSnapshotDate.plusMonths(1);

                if (daysSinceLatest > 35 && today.isAfter(safeSimulationEndDate)) {
                    if (chainStatus == BacktestReportDto.ChainIntegrityStatus.VALID) {
                        chainStatus = BacktestReportDto.ChainIntegrityStatus.MISSING_LATEST_SNAPSHOT;
                    }
                    requiresNewerSnapshot = true;
                    if (integrityWarningMessage == null) {
                        integrityWarningMessage = String.format(
                                "Sistemdeki en güncel rapor '%s' tarihlidir. Simülasyon güvenli sınır olan %s tarihine kadar tamamlandı. Güncel canlı seansa bağlanmak için lütfen yeni dönem portföy raporunu sisteme yükleyiniz.",
                                latestSnapshotDate, safeSimulationEndDate);
                    }
                }
            }
        }

        LocalDate targetEnd = endDate != null ? endDate : today;
        LocalDate effectiveEnd = targetEnd;

        if (requiresNewerSnapshot && safeSimulationEndDate != null && effectiveEnd.isAfter(safeSimulationEndDate)) {
            effectiveEnd = safeSimulationEndDate;
        }

        LocalDate requestedStart = startDate != null ? startDate
                : (minTestableDate != null ? minTestableDate : effectiveEnd.minusDays(60));
        LocalDate effectiveStart = requestedStart;
        if (minTestableDate != null && effectiveStart.isBefore(minTestableDate)) {
            effectiveStart = minTestableDate;
        }

        if (effectiveStart.isAfter(effectiveEnd)) {
            return buildEmptyReport(fund, effectiveStart, effectiveEnd, chainStatus, requiresNewerSnapshot,
                    integrityWarningMessage, safeSimulationEndDate, availableSnapshotCount, minTestableDate,
                    "Belirtilen tarih aralığı geçerli simülasyon sınırları dışında.");
        }

        LocalDate tefasQueryStart = effectiveStart.minusDays(15);
        List<TefasFundDto> rawTefas = tefasClient.fetchHistoricalPrices(normalizedCode, tefasQueryStart, effectiveEnd);
        if (rawTefas == null || rawTefas.size() < 2) {
            log.warn("[BacktestService] TEFAS'tan en az 2 günlük veri alınamadı: Fon='{}'", normalizedCode);
            return buildEmptyReport(fund, effectiveStart, effectiveEnd, chainStatus, requiresNewerSnapshot,
                    integrityWarningMessage, safeSimulationEndDate, availableSnapshotCount, minTestableDate,
                    "Belirtilen tarih aralığında TEFAS resmi kapanış verisi bulunamadı.");
        }

        List<TefasFundDto> tefasHistory = new ArrayList<>(rawTefas);
        tefasHistory.sort(Comparator.comparing(TefasFundDto::getPriceDate));

        LocalDate minTestDate = tefasHistory.get(0).getPriceDate();
        LocalDate maxTestDate = tefasHistory.get(tefasHistory.size() - 1).getPriceDate();

        Map<UUID, List<Holding>> holdingsBySnapshotId = new HashMap<>();
        Map<String, Map<LocalDate, BigDecimal>> tickerHistoryCache = null;
        if (historicalPriceOverride == null && historicalPriceProvider != null) {
            tickerHistoryCache = prefetchHistoricalCloses(
                    allSnapshots, holdingsBySnapshotId, minTestDate, maxTestDate);
        }

        List<BacktestReportDto.DailyBacktestRecord> dailyRecords = new ArrayList<>();
        List<String> transitionLogs = new ArrayList<>();
        BigDecimal sumAbsoluteErrors = BigDecimal.ZERO;
        BigDecimal sumSquaredErrors = BigDecimal.ZERO;
        int directionalMatchCount = 0;
        int perfectDaysCount = 0;
        int acceptableDaysCount = 0;
        int anomalyDaysCount = 0;

        BigDecimal maxError = BigDecimal.ZERO;
        LocalDate maxErrorDate = null;
        BigDecimal minError = null;
        LocalDate minErrorDate = null;

        ToleranceConfig toleranceConfig = null;

        UUID activeSnapshotId = null;
        Map<UUID, BigDecimal> currentDriftedWeights = new HashMap<>();
        BigDecimal cumulativeEstimated = BigDecimal.ONE;
        BigDecimal cumulativeActual = BigDecimal.ONE;

        for (int i = 1; i < tefasHistory.size(); i++) {
            TefasFundDto previousTefas = tefasHistory.get(i - 1);
            TefasFundDto currentTefas = tefasHistory.get(i);
            LocalDate previousDate = previousTefas.getPriceDate();
            LocalDate testDate = currentTefas.getPriceDate();

            if (testDate == null || testDate.isBefore(effectiveStart)) {
                continue;
            }

            BigDecimal pPrev = previousTefas.getUnitPrice();
            BigDecimal pCurr = currentTefas.getUnitPrice();

            if (pPrev == null || pCurr == null || pPrev.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            BigDecimal actualReturn = pCurr.subtract(pPrev)
                    .divide(pPrev, FINAL_SCALE, RoundingMode.HALF_UP);

            FundSnapshot activeSnapshot = resolvePointInTimeSnapshot(allSnapshots, normalizedCode, testDate);
            if (activeSnapshot == null) {
                log.debug("[BacktestService] Test günü {} için < testDate snapshot yok, atlandı.", testDate);
                continue;
            }

            List<Holding> holdings = holdingsBySnapshotId.computeIfAbsent(
                    activeSnapshot.getId(),
                    id -> holdingRepository.findBySnapshotIdWithInstrument(id));
            if (holdings == null || holdings.isEmpty()) {
                continue;
            }

            boolean snapshotChanged = !Objects.equals(activeSnapshotId, activeSnapshot.getId());
            if (snapshotChanged) {
                activeSnapshotId = activeSnapshot.getId();
                initializeSnapshotWeights(activeSnapshot, holdings, previousDate, tickerHistoryCache, currentDriftedWeights);
                String transitionLog = String.format(
                        "%s: '%s' tarihli portföy raporu devreye girdi (%d varlık).",
                        testDate, activeSnapshot.getSnapshotDate(), holdings.size());
                transitionLogs.add(transitionLog);
                log.info("[BacktestService] {}", transitionLog);
            }

            if (toleranceConfig == null) {
                toleranceConfig = determineTolerance(fund, holdings);
            }

            Map<String, MarketPriceDto> dayPriceMap;
            if (historicalPriceOverride != null && historicalPriceOverride.containsKey(testDate)) {
                dayPriceMap = historicalPriceOverride.get(testDate);
            } else if (tickerHistoryCache != null && !tickerHistoryCache.isEmpty()) {
                dayPriceMap = resolveHistoricalPricesForDay(holdings, testDate, previousDate, tickerHistoryCache);
            } else {
                dayPriceMap = Collections.emptyMap();
            }

            SimulatedEstimate estimate = calculateDailyEstimateAndApplyDrift(
                    fund, holdings, dayPriceMap, currentDriftedWeights, previousDate, testDate);

            BigDecimal estimatedReturn = estimate.netReturn;
            BigDecimal errorDiff = estimatedReturn.subtract(actualReturn).setScale(FINAL_SCALE, RoundingMode.HALF_UP);
            BigDecimal absoluteError = errorDiff.abs();

            boolean directionMatched = estimatedReturn.signum() == actualReturn.signum();
            if (directionMatched) {
                directionalMatchCount++;
            }

            String toleranceStatus;
            if (absoluteError.compareTo(toleranceConfig.getStrictThreshold()) <= 0) {
                perfectDaysCount++;
                toleranceStatus = "KUSURSUZ 🟢";
            } else if (absoluteError.compareTo(toleranceConfig.getNormalThreshold()) <= 0) {
                acceptableDaysCount++;
                toleranceStatus = "TOLERANS_İÇİ 🟡";
            } else {
                anomalyDaysCount++;
                toleranceStatus = "ANOMALİ 🔴";
            }

            sumAbsoluteErrors = sumAbsoluteErrors.add(absoluteError);
            sumSquaredErrors = sumSquaredErrors.add(errorDiff.multiply(errorDiff));

            if (absoluteError.compareTo(maxError) > 0) {
                maxError = absoluteError;
                maxErrorDate = testDate;
            }

            if (minError == null || absoluteError.compareTo(minError) < 0) {
                minError = absoluteError;
                minErrorDate = testDate;
            }

            // Birikimli getiri çarpımı: Π(1 + R_t) - 1
            cumulativeEstimated = cumulativeEstimated.multiply(BigDecimal.ONE.add(estimatedReturn))
                    .setScale(12, RoundingMode.HALF_UP);
            cumulativeActual = cumulativeActual.multiply(BigDecimal.ONE.add(actualReturn))
                    .setScale(12, RoundingMode.HALF_UP);

            BigDecimal estimatedTefasPrice = pPrev.multiply(BigDecimal.ONE.add(estimatedReturn))
                    .setScale(6, RoundingMode.HALF_UP);

            dailyRecords.add(BacktestReportDto.DailyBacktestRecord.builder()
                    .date(testDate)
                    .snapshotDateUsed(activeSnapshot.getSnapshotDate())
                    .previousTefasPrice(pPrev)
                    .actualTefasPrice(pCurr)
                    .estimatedTefasPrice(estimatedTefasPrice)
                    .actualReturn(actualReturn)
                    .estimatedReturn(estimatedReturn)
                    .errorDiff(errorDiff)
                    .absoluteError(absoluteError)
                    .directionMatched(directionMatched)
                    .coverageRatio(estimate.coverageRatio)
                    .toleranceStatus(toleranceStatus)
                    .cumulativeEstimatedReturn(
                            cumulativeEstimated.subtract(BigDecimal.ONE).setScale(FINAL_SCALE, RoundingMode.HALF_UP))
                    .cumulativeActualReturn(
                            cumulativeActual.subtract(BigDecimal.ONE).setScale(FINAL_SCALE, RoundingMode.HALF_UP))
                    .snapshotTransitionDay(snapshotChanged)
                    .transitionRemark(snapshotChanged
                            ? String.format("Yeni Rapor (%s) Devreye Alındı - Drift Sıfırlandı",
                                    activeSnapshot.getSnapshotDate())
                            : null)
                    .build());
        }

        if (dailyRecords.isEmpty()) {
            return buildEmptyReport(fund, effectiveStart, effectiveEnd, chainStatus, requiresNewerSnapshot,
                    integrityWarningMessage, safeSimulationEndDate, availableSnapshotCount, minTestableDate,
                    "Belirtilen tarih aralığında eşleşen portföy snapshot ve TEFAS verisi bulunamadı.");
        }

        if (toleranceConfig == null) {
            toleranceConfig = determineTolerance(fund, Collections.emptyList());
        }

        int totalDays = dailyRecords.size();
        BigDecimal totalDaysBd = BigDecimal.valueOf(totalDays);

        // MAE = (1/N) * Σ|e_i|, RMSE = sqrt((1/N) * Σe_i^2)
        BigDecimal mae = sumAbsoluteErrors.divide(totalDaysBd, FINAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal meanSquaredError = sumSquaredErrors.divide(totalDaysBd, MSE_SCALE, RoundingMode.HALF_UP);
        BigDecimal rmse = meanSquaredError.sqrt(new MathContext(12, RoundingMode.HALF_UP))
                .setScale(FINAL_SCALE, RoundingMode.HALF_UP);

        BigDecimal directionalAccuracy = BigDecimal.valueOf(directionalMatchCount)
                .divide(totalDaysBd, 4, RoundingMode.HALF_UP);
        BigDecimal overallSuccessRate = BigDecimal.valueOf(perfectDaysCount + acceptableDaysCount)
                .divide(totalDaysBd, 4, RoundingMode.HALF_UP);
        BigDecimal strictSuccessRate = BigDecimal.valueOf(perfectDaysCount)
                .divide(totalDaysBd, 4, RoundingMode.HALF_UP);

        BacktestReportDto.RollingWindowSummary oneWeekSummary = calculateWindowSummary(
                "1 HAFTA (5 GÜN)", dailyRecords, 5, toleranceConfig);
        BacktestReportDto.RollingWindowSummary oneMonthSummary = calculateWindowSummary(
                "1 AY (22 GÜN)", dailyRecords, 22, toleranceConfig);
        BacktestReportDto.RollingWindowSummary twoMonthsSummary = calculateWindowSummary(
                "44 İş Günü (~2 Ay)", dailyRecords, 44, toleranceConfig);

        boolean isSufficient = totalDays >= MIN_REQUIRED_DAYS;
        String status = isSufficient ? "SUCCESS" : "INSUFFICIENT_HISTORY";
        String message = isSufficient
                ? "Backtest ekonometrik analizi başarıyla tamamlandı (" + totalDays + " seans günü)."
                : "Backtest ekonometrik analizi için en az " + MIN_REQUIRED_DAYS
                        + " günlük işlem verisi gereklidir (Mevcut: " + totalDays + " gün).";

        return BacktestReportDto.builder()
                .fundCode(normalizedCode)
                .fundTitle(fund.getTitle())
                .startDate(effectiveStart)
                .endDate(effectiveEnd)
                .status(status)
                .message(message)
                .minDaysRequired(MIN_REQUIRED_DAYS)
                .availableSnapshotCount(availableSnapshotCount)
                .earliestTestableDate(minTestableDate)
                .latestTestableDate(maxTestDate)
                .snapshotTransitionLogs(transitionLogs)
                .chainStatus(chainStatus)
                .requiresNewerSnapshot(requiresNewerSnapshot)
                .integrityWarningMessage(integrityWarningMessage)
                .safeSimulationEndDate(safeSimulationEndDate)
                .totalDaysTested(totalDays)
                .oneWeekSummary(oneWeekSummary)
                .oneMonthSummary(oneMonthSummary)
                .twoMonthsSummary(twoMonthsSummary)
                .meanAbsoluteError(mae)
                .rootMeanSquaredError(rmse)
                .maxError(maxError)
                .maxErrorDate(maxErrorDate)
                .minError(minError != null ? minError : BigDecimal.ZERO)
                .minErrorDate(minErrorDate)
                .directionalAccuracy(directionalAccuracy)
                .successRate(overallSuccessRate)
                .strictSuccessRate(strictSuccessRate)
                .fundCategory(toleranceConfig.getCategory())
                .ruleExplanation(toleranceConfig.getExplanation())
                .appliedNormalThreshold(toleranceConfig.getNormalThreshold())
                .appliedStrictThreshold(toleranceConfig.getStrictThreshold())
                .perfectDaysCount(perfectDaysCount)
                .acceptableDaysCount(acceptableDaysCount)
                .anomalyDaysCount(anomalyDaysCount)
                .dailyRecords(dailyRecords)
                .build();
    }

    /**
     * Yeni snapshot devreye girdiğinde başlangıç ağırlıklarını yükler; simülasyon ay ortasında
     * başlıyorsa rapor tarihinden {@code previousDate} kapanışına kadar ağırlık kaymasını uygular.
     */
    private void initializeSnapshotWeights(
            FundSnapshot activeSnapshot,
            List<Holding> holdings,
            LocalDate previousDate,
            Map<String, Map<LocalDate, BigDecimal>> tickerHistoryCache,
            Map<UUID, BigDecimal> currentDriftedWeights) {

        currentDriftedWeights.clear();

        boolean isMidMonthStart = activeSnapshot.getSnapshotDate() != null
                && previousDate != null
                && previousDate.isAfter(activeSnapshot.getSnapshotDate())
                && tickerHistoryCache != null && !tickerHistoryCache.isEmpty()
                && weightDriftService != null;

        if (isMidMonthStart) {
            InstrumentClassificationService cls = classifier();
            Map<String, BigDecimal> prevCloses = new HashMap<>();
            for (Holding h : holdings) {
                if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                    continue;
                }
                String ticker = h.getInstrument().getTicker().trim().toUpperCase(Locale.ROOT);
                AssetClass ac = h.getInstrument().getAssetClass();
                String title = h.getInstrument().getTitle();
                if (cls.isNonPriceDriftedAsset(ticker, ac, title)) {
                    continue;
                }
                Map<LocalDate, BigDecimal> hist = tickerHistoryCache.get(ticker);
                if ((hist == null || hist.isEmpty()) && cls.isViopDerivative(ticker, ac, title)) {
                    String underlying = cls.extractUnderlyingTicker(ticker, title);
                    if (underlying != null) {
                        hist = tickerHistoryCache.get(underlying);
                        BigDecimal close = findLatestCloseOnOrBefore(hist, previousDate);
                        if (close != null) {
                            prevCloses.put(underlying, close);
                        }
                    }
                } else {
                    BigDecimal close = findLatestCloseOnOrBefore(hist, previousDate);
                    if (close != null) {
                        prevCloses.put(ticker, close);
                    }
                }
            }

            if (!prevCloses.isEmpty()) {
                List<DriftedHoldingDto> drifted = weightDriftService.calculateDriftWithPreviousCloses(holdings, prevCloses);
                if (drifted != null && !drifted.isEmpty()) {
                    for (DriftedHoldingDto dto : drifted) {
                        if (dto.getHoldingId() != null && dto.getEffectiveWeight() != null) {
                            currentDriftedWeights.put(dto.getHoldingId(), dto.getEffectiveWeight());
                        }
                    }
                    return;
                }
            }
        }

        for (Holding h : holdings) {
            BigDecimal initialW = h.getWeightRatio() != null ? h.getWeightRatio() : BigDecimal.ZERO;
            currentDriftedWeights.put(h.getId(), initialW);
        }
    }

    /**
     * Tek bir işlem gününün net tahmini getirisini (brüt - takvim günü gider payı) hesaplar ve
     * ertesi gün için ağırlıkları {@code w_i(t+1) = w_i(t) * (1 + r_i) / NAV_ratio} formülüyle günceller.
     */
    private SimulatedEstimate calculateDailyEstimateAndApplyDrift(
            Fund fund,
            List<Holding> holdings,
            Map<String, MarketPriceDto> priceMap,
            Map<UUID, BigDecimal> currentDriftedWeights,
            LocalDate previousDate,
            LocalDate testDate) {

        InstrumentClassificationService cls = classifier();
        BigDecimal annualPolicyRate = effectivePolicyRate();
        BigDecimal grossReturnRaw = BigDecimal.ZERO;
        BigDecimal coveredWeightSum = BigDecimal.ZERO;
        BigDecimal totalEffectiveWeightSum = BigDecimal.ZERO;

        Map<UUID, BigDecimal> nextDayExposure = new HashMap<>(holdings.size());
        BigDecimal navRatio = BigDecimal.ONE;

        long calendarDays = Math.max(1, ChronoUnit.DAYS.between(previousDate, testDate));

        for (Holding holding : holdings) {
            UUID hId = holding.getId();
            BigDecimal effectiveWeight = currentDriftedWeights.getOrDefault(
                    hId,
                    holding.getWeightRatio() != null ? holding.getWeightRatio() : BigDecimal.ZERO);

            totalEffectiveWeightSum = totalEffectiveWeightSum.add(effectiveWeight.abs());

            String ticker = holding.getInstrument() != null ? holding.getInstrument().getTicker() : "UNKNOWN";
            String normalizedTicker = ticker != null ? ticker.trim().toUpperCase(Locale.ROOT) : "UNKNOWN";
            String title = holding.getInstrument() != null ? holding.getInstrument().getTitle() : ticker;
            AssetClass assetClass = holding.getInstrument() != null ? holding.getInstrument().getAssetClass() : AssetClass.EQUITY;
            boolean isShort = Boolean.TRUE.equals(holding.getIsShort());

            MarketPriceDto priceDto = (priceMap != null) ? priceMap.get(normalizedTicker) : null;
            BigDecimal assetReturn;
            boolean isCovered;

            if (cls.isMoneyMarketOrRepo(ticker, assetClass, title)) {
                assetReturn = annualPolicyRate.multiply(BigDecimal.valueOf(calendarDays))
                        .divide(BigDecimal.valueOf(365), FINAL_SCALE, RoundingMode.HALF_UP);
                isCovered = true;
            } else if (cls.isBond(ticker, assetClass, title)) {
                assetReturn = BigDecimal.ZERO;
                isCovered = false;
            } else if (priceDto != null && priceDto.getDailyChangeRatio() != null) {
                assetReturn = priceDto.getDailyChangeRatio();
                isCovered = true;
            } else if (cls.isViopDerivative(ticker, assetClass, title)) {
                String underlyingTicker = cls.extractUnderlyingTicker(ticker, title);
                MarketPriceDto underlyingPrice = (underlyingTicker != null && priceMap != null)
                        ? priceMap.get(underlyingTicker)
                        : null;
                if (underlyingPrice != null && underlyingPrice.getDailyChangeRatio() != null) {
                    assetReturn = underlyingPrice.getDailyChangeRatio();
                    isCovered = true;
                } else {
                    assetReturn = BigDecimal.ZERO;
                    isCovered = false;
                }
            } else {
                assetReturn = BigDecimal.ZERO;
                isCovered = false;
            }

            if (isCovered) {
                coveredWeightSum = coveredWeightSum.add(effectiveWeight.abs());
            }

            BigDecimal effectiveAssetReturn = isShort ? assetReturn.negate() : assetReturn;
            BigDecimal contribution = effectiveWeight.multiply(effectiveAssetReturn);
            grossReturnRaw = grossReturnRaw.add(contribution);

            navRatio = navRatio.add(contribution);
            BigDecimal exposureGrowth = BigDecimal.ONE.add(assetReturn);
            nextDayExposure.put(hId, effectiveWeight.multiply(exposureGrowth));
        }

        if (navRatio.compareTo(MIN_SAFE_NAV_RATIO) >= 0) {
            for (Map.Entry<UUID, BigDecimal> entry : nextDayExposure.entrySet()) {
                BigDecimal normalizedWeight = entry.getValue().divide(navRatio, 10, RoundingMode.HALF_UP);
                currentDriftedWeights.put(entry.getKey(), normalizedWeight);
            }
        }

        BigDecimal annualFee = fund.getAnnualFeeRatio() != null ? fund.getAnnualFeeRatio() : BigDecimal.ZERO;
        BigDecimal dailyFee = annualFee.multiply(BigDecimal.valueOf(calendarDays))
                .divide(BigDecimal.valueOf(365), FINAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal netReturn = grossReturnRaw.subtract(dailyFee).setScale(FINAL_SCALE, RoundingMode.HALF_UP);

        BigDecimal coverageRatio = BigDecimal.ZERO;
        if (totalEffectiveWeightSum.compareTo(BigDecimal.ZERO) > 0) {
            coverageRatio = coveredWeightSum.divide(totalEffectiveWeightSum, 4, RoundingMode.HALF_UP);
        }

        return new SimulatedEstimate(netReturn, coverageRatio);
    }

    private Map<String, Map<LocalDate, BigDecimal>> prefetchHistoricalCloses(
            List<FundSnapshot> snapshots,
            Map<UUID, List<Holding>> holdingsBySnapshotId,
            LocalDate minDate,
            LocalDate maxDate) {
        if (snapshots == null || snapshots.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            InstrumentClassificationService cls = classifier();
            Set<String> allTickers = new LinkedHashSet<>();
            for (FundSnapshot snap : snapshots) {
                if (snap == null || snap.getId() == null) {
                    continue;
                }
                List<Holding> hList = holdingsBySnapshotId.computeIfAbsent(
                        snap.getId(),
                        id -> holdingRepository.findBySnapshotIdWithInstrument(id));
                if (hList == null) {
                    continue;
                }
                for (Holding h : hList) {
                    if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                        continue;
                    }
                    String t = h.getInstrument().getTicker().trim().toUpperCase(Locale.ROOT);
                    AssetClass ac = h.getInstrument().getAssetClass();
                    String title = h.getInstrument().getTitle();
                    if (cls.isNonTradableForEquityHistory(t, ac, title)) {
                        continue;
                    }
                    allTickers.add(t);
                    String underlying = cls.extractUnderlyingTicker(t, title);
                    if (underlying != null && !underlying.isBlank()) {
                        allTickers.add(underlying);
                    }
                }
            }

            if (!allTickers.isEmpty()) {
                LocalDate queryStart = minDate.minusDays(15);
                return historicalPriceProvider.getHistoricalClosesBatch(
                        new ArrayList<>(allTickers), queryStart, maxDate);
            }
        } catch (Exception e) {
            log.warn("[BacktestService] Tarihsel batch veri çekiminde hata: {}", e.getMessage());
        }
        return Collections.emptyMap();
    }

    private Map<String, MarketPriceDto> resolveHistoricalPricesForDay(
            List<Holding> holdings,
            LocalDate testDate,
            LocalDate previousDate,
            Map<String, Map<LocalDate, BigDecimal>> tickerHistoryCache) {

        Map<String, MarketPriceDto> result = new HashMap<>();
        if (holdings == null || tickerHistoryCache == null) {
            return result;
        }

        InstrumentClassificationService cls = classifier();
        for (Holding h : holdings) {
            if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                continue;
            }
            String cleanTicker = h.getInstrument().getTicker().trim().toUpperCase(Locale.ROOT);
            AssetClass assetClass = h.getInstrument().getAssetClass();
            String title = h.getInstrument().getTitle();

            if (cls.isNonTradableForEquityHistory(cleanTicker, assetClass, title)) {
                continue;
            }

            Map<LocalDate, BigDecimal> history = tickerHistoryCache.get(cleanTicker);
            if ((history == null || history.isEmpty()) && cls.isViopDerivative(cleanTicker, assetClass, title)) {
                String underlying = cls.extractUnderlyingTicker(cleanTicker, title);
                if (underlying != null) {
                    history = tickerHistoryCache.get(underlying);
                }
            }
            if (history == null || history.isEmpty()) {
                continue;
            }

            BigDecimal pCurr = history.getOrDefault(testDate, findLatestCloseOnOrBefore(history, testDate));
            BigDecimal pPrev = history.getOrDefault(previousDate, findLatestCloseOnOrBefore(history, previousDate));

            if (pCurr != null && pPrev != null && pPrev.compareTo(BigDecimal.ZERO) > 0) {
                result.put(cleanTicker, MarketPriceDto.of(cleanTicker, pCurr, pPrev, "HISTORICAL_YAHOO"));
            }
        }
        return result;
    }

    private BigDecimal findLatestCloseOnOrBefore(Map<LocalDate, BigDecimal> history, LocalDate date) {
        if (history == null || date == null) {
            return null;
        }
        return history.entrySet().stream()
                .filter(e -> !e.getKey().isAfter(date) && e.getValue() != null
                        && e.getValue().compareTo(BigDecimal.ZERO) > 0)
                .max(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .orElse(null);
    }

    /**
     * Fonun varlık dağılımı ve unvanına göre kategori bazlı strict/normal hata tolerans eşiklerini belirler.
     */
    private ToleranceConfig determineTolerance(Fund fund, List<Holding> sampleHoldings) {
        BigDecimal equityWeight = BigDecimal.ZERO;
        BigDecimal depositWeight = BigDecimal.ZERO;
        BigDecimal bondWeight = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;

        for (Holding h : sampleHoldings) {
            BigDecimal w = h.getWeightRatio() != null ? h.getWeightRatio().abs() : BigDecimal.ZERO;
            totalWeight = totalWeight.add(w);
            AssetClass ac = h.getInstrument() != null ? h.getInstrument().getAssetClass() : AssetClass.EQUITY;
            if (ac == AssetClass.EQUITY) {
                equityWeight = equityWeight.add(w);
            } else if (ac == AssetClass.DEPOSIT) {
                depositWeight = depositWeight.add(w);
            } else if (ac == AssetClass.BOND) {
                bondWeight = bondWeight.add(w);
            }
        }

        double equityRatio = totalWeight.compareTo(BigDecimal.ZERO) > 0
                ? equityWeight.divide(totalWeight, 4, RoundingMode.HALF_UP).doubleValue()
                : 0.0;
        double depositRatio = totalWeight.compareTo(BigDecimal.ZERO) > 0
                ? depositWeight.divide(totalWeight, 4, RoundingMode.HALF_UP).doubleValue()
                : 0.0;
        double bondRatio = totalWeight.compareTo(BigDecimal.ZERO) > 0
                ? bondWeight.divide(totalWeight, 4, RoundingMode.HALF_UP).doubleValue()
                : 0.0;

        String title = InstrumentClassificationService.normalizeAsciiUpper(fund.getTitle());

        if (depositRatio >= 0.70 || title.contains("PARA PIYASASI") || title.contains("LIKIT")
                || title.contains("KISA VADELI")) {
            return new ToleranceConfig(
                    "PARA PİYASASI / LİKİT",
                    new BigDecimal("0.0002"),
                    new BigDecimal("0.0005"),
                    "Para piyasası ve likit fonlarda günlük volatilite çok düşüktür; %0.05 tolerans sınırı uygulanır.");
        } else if (bondRatio >= 0.60 || title.contains("BORCLANMA") || title.contains("TAHVIL")
                || title.contains("BONO")) {
            return new ToleranceConfig(
                    "BORÇLANMA ARAÇLARI",
                    new BigDecimal("0.0010"),
                    new BigDecimal("0.0020"),
                    "Tahvil/Bono fonlarında faiz getirisi ağırlıklı olduğundan %0.20 tolerans sınırı uygulanır.");
        } else if (equityRatio >= 0.50 || title.contains("HISSE")) {
            boolean isHighBetaOrTech = title.contains("TEKNOLOJI") || title.contains("BILISIM")
                    || "TTE".equals(fund.getCode()) || "ICZ".equals(fund.getCode());

            if (isHighBetaOrTech) {
                return new ToleranceConfig(
                        "TEKNOLOJİ / TEMATİK HİSSE (YÜKSEK BETA)",
                        new BigDecimal("0.0050"),
                        new BigDecimal("0.0125"),
                        "BIST teknoloji ve tematik hisselerde seans içi oynaklık yüksek (%3-%6) olduğundan tolerans sınırı %1.25 olarak uygulanır.");
            }

            return new ToleranceConfig(
                    "HİSSE SENEDİ AĞIRLIKLI",
                    new BigDecimal("0.0020"),
                    new BigDecimal("0.0050"),
                    "Hisse senedi fonlarında seans içi volatilite yüksek olduğundan normal eşik %0.50, kusursuz eşik %0.20'dir.");
        } else {
            return new ToleranceConfig(
                    "DENGELİ / DEĞİŞKEN",
                    new BigDecimal("0.0015"),
                    new BigDecimal("0.0035"),
                    "Karma ve değişken fonlarda çoklu varlık sınıfları nedeniyle tolerans sınırı %0.35 olarak işletilir.");
        }
    }

    private BacktestReportDto.RollingWindowSummary calculateWindowSummary(
            String label,
            List<BacktestReportDto.DailyBacktestRecord> allRecords,
            int windowSize,
            ToleranceConfig toleranceConfig) {

        if (allRecords == null || allRecords.isEmpty()) {
            return BacktestReportDto.RollingWindowSummary.builder().windowLabel(label).daysCount(0).build();
        }

        int fromIndex = Math.max(0, allRecords.size() - windowSize);
        List<BacktestReportDto.DailyBacktestRecord> subList = allRecords.subList(fromIndex, allRecords.size());

        int count = subList.size();
        BigDecimal countBd = BigDecimal.valueOf(count);

        BigDecimal sumAbs = BigDecimal.ZERO;
        BigDecimal sumSq = BigDecimal.ZERO;
        int dirMatch = 0;
        int successCount = 0;

        for (BacktestReportDto.DailyBacktestRecord r : subList) {
            sumAbs = sumAbs.add(r.getAbsoluteError());
            sumSq = sumSq.add(r.getErrorDiff().multiply(r.getErrorDiff()));
            if (r.isDirectionMatched()) {
                dirMatch++;
            }
            if (r.getAbsoluteError().compareTo(toleranceConfig.getNormalThreshold()) <= 0) {
                successCount++;
            }
        }

        BigDecimal mae = sumAbs.divide(countBd, FINAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal mse = sumSq.divide(countBd, MSE_SCALE, RoundingMode.HALF_UP);
        BigDecimal rmse = mse.sqrt(new MathContext(12, RoundingMode.HALF_UP))
                .setScale(FINAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal dirAcc = BigDecimal.valueOf(dirMatch).divide(countBd, 4, RoundingMode.HALF_UP);
        BigDecimal succRate = BigDecimal.valueOf(successCount).divide(countBd, 4, RoundingMode.HALF_UP);

        return BacktestReportDto.RollingWindowSummary.builder()
                .windowLabel(label)
                .daysCount(count)
                .meanAbsoluteError(mae)
                .rootMeanSquaredError(rmse)
                .directionalAccuracy(dirAcc)
                .successRate(succRate)
                .build();
    }

    /**
     * Look-ahead bias'ı önlemek için yalnızca {@code snapshotDate < testDate} koşulunu sağlayan en güncel snapshot'ı seçer.
     */
    private FundSnapshot resolvePointInTimeSnapshot(
            List<FundSnapshot> preloadedSnapshots, String normalizedCode, LocalDate testDate) {
        if (preloadedSnapshots != null && !preloadedSnapshots.isEmpty()) {
            FundSnapshot best = null;
            for (FundSnapshot snap : preloadedSnapshots) {
                if (snap.getSnapshotDate() != null && snap.getSnapshotDate().isBefore(testDate)) {
                    if (best == null || snap.getSnapshotDate().isAfter(best.getSnapshotDate())) {
                        best = snap;
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        List<FundSnapshot> queried = fundSnapshotRepository.findLatestByFundCodeAndDateBefore(
                normalizedCode, testDate, PageRequest.of(0, 1));
        return (queried != null && !queried.isEmpty()) ? queried.get(0) : null;
    }

    private BacktestReportDto buildEmptyReport(
            Fund fund,
            LocalDate startDate,
            LocalDate endDate,
            BacktestReportDto.ChainIntegrityStatus chainStatus,
            boolean requiresNewerSnapshot,
            String integrityWarningMessage,
            LocalDate safeSimulationEndDate,
            int availableSnapshotCount,
            LocalDate earliestTestableDate,
            String message) {
        return BacktestReportDto.builder()
                .fundCode(fund.getCode())
                .fundTitle(fund.getTitle())
                .startDate(startDate)
                .endDate(endDate)
                .status("NO_DATA")
                .message(message != null ? message : "Belirtilen tarih aralığında TEFAS resmi kapanış verisi bulunamadı.")
                .chainStatus(chainStatus != null ? chainStatus : BacktestReportDto.ChainIntegrityStatus.VALID)
                .requiresNewerSnapshot(requiresNewerSnapshot || chainStatus == BacktestReportDto.ChainIntegrityStatus.MISSING_LATEST_SNAPSHOT)
                .integrityWarningMessage(integrityWarningMessage)
                .safeSimulationEndDate(safeSimulationEndDate)
                .minDaysRequired(MIN_REQUIRED_DAYS)
                .availableSnapshotCount(availableSnapshotCount)
                .earliestTestableDate(earliestTestableDate)
                .totalDaysTested(0)
                .snapshotTransitionLogs(Collections.emptyList())
                .dailyRecords(Collections.emptyList())
                .build();
    }

    private record SimulatedEstimate(BigDecimal netReturn, BigDecimal coverageRatio) {
    }

    private record ToleranceConfig(
            String category,
            BigDecimal strictThreshold,
            BigDecimal normalThreshold,
            String explanation) {
        public String getCategory() {
            return category;
        }

        public BigDecimal getStrictThreshold() {
            return strictThreshold;
        }

        public BigDecimal getNormalThreshold() {
            return normalThreshold;
        }

        public String getExplanation() {
            return explanation;
        }
    }
}
