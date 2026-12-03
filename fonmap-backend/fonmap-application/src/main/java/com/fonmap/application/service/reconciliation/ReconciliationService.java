package com.fonmap.application.service.reconciliation;

import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.reconciliation.dto.ReconciliationDto;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.entity.ReconciliationResult;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.client.HistoricalPriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import com.fonmap.infrastructure.config.PolicyRateProperties;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import com.fonmap.infrastructure.service.InstrumentClassificationService;
import com.fonmap.infrastructure.service.PriceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Gün sonu model tahminlerini resmi TEFAS getirileriyle karşılaştıran mutabakat servisi.
 * Eksik seans içi tahminleri tarihsel kapanışlarla yeniden kurgular, sapmaları kaydeder ve
 * MAE, RMSE ile yön doğruluğu metriklerini hesaplar.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconciliationService {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final int CALC_SCALE = 6;
    private static final int MSE_SCALE = 16;

    private final FundRepository fundRepository;
    private final EstimateRunRepository estimateRunRepository;
    private final ReconciliationResultRepository reconciliationResultRepository;
    private final TefasClient tefasClient;

    @Autowired(required = false)
    private FundSnapshotRepository fundSnapshotRepository;

    @Autowired(required = false)
    private HoldingRepository holdingRepository;

    @Autowired(required = false)
    private PriceService priceService;

    @Autowired(required = false)
    private WeightDriftService weightDriftService;

    @Autowired(required = false)
    private HistoricalPriceProvider historicalPriceProvider;

    @Autowired(required = false)
    private MarketHolidayRepository marketHolidayRepository;

    @Autowired(required = false)
    private InstrumentClassificationService classificationService = new InstrumentClassificationService();

    @Autowired(required = false)
    private PolicyRateProperties policyRateProperties = new PolicyRateProperties();

    @Autowired(required = false)
    private Clock clock = Clock.system(ISTANBUL_ZONE);

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private BacktestCacheService backtestCacheService;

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

    /**
     * Belirtilen fon ve işlem günü için seans sonu tahmini ile resmi TEFAS getirisini karşılaştırır;
     * sapmayı (errorDiff = tahmin - gerçek) veritabanına işler ve ilgili backtest önbelleğini temizler.
     */
    public ReconciliationDto reconcileFund(String fundCode, LocalDate targetDate) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        if (targetDate == null) {
            throw new IllegalArgumentException("Mutabakat tarihi boş olamaz.");
        }

        String cleanCode = fundCode.trim().toUpperCase(Locale.ROOT);

        Fund fund = fundRepository.findByCode(cleanCode)
                .orElseThrow(() -> new IllegalArgumentException("Fon veritabanında bulunamadı: " + cleanCode));

        LocalDateTime startOfDay = targetDate.atStartOfDay();
        LocalDateTime endOfDay = targetDate.atTime(23, 59, 59);

        List<EstimateRun> dailyEstimates = estimateRunRepository.findEstimateHistory(fund.getId(), startOfDay, endOfDay);

        BigDecimal predictedReturn;
        if (!dailyEstimates.isEmpty()) {
            EstimateRun finalEstimate = dailyEstimates.get(dailyEstimates.size() - 1);
            predictedReturn = finalEstimate.getEstimatedReturn();
        } else {
            predictedReturn = reconstructPredictedReturn(fund, targetDate);
            if (predictedReturn == null) {
                log.warn("[Reconciliation] [STATUS=UNVERIFIED] Fon='{}' için {} tarihinde tahmin veya portföy verisi yok.",
                        cleanCode, targetDate);
                return buildUnverifiedDto(fund, targetDate);
            }
            log.info("[Reconciliation] [STATUS=RECONSTRUCTED] [DATE={}] Fon='{}' tahmini geriye dönük üretildi: %{}",
                    targetDate, cleanCode,
                    predictedReturn.multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP));
        }

        Optional<TefasFundDto> tefasOpt = tefasClient.fetchFundPrice(cleanCode, targetDate);

        if (tefasOpt.isEmpty() || tefasOpt.get().getDailyReturn() == null) {
            log.warn("[Reconciliation] [STATUS=PENDING] [DATE={}] TEFAS'ta fon '{}' için resmi getiri henüz yok.",
                    targetDate, cleanCode);
            return buildPendingDto(fund, targetDate, predictedReturn);
        }

        TefasFundDto tefasData = tefasOpt.get();
        if (tefasData.getPriceDate() != null && !tefasData.getPriceDate().equals(targetDate)) {
            log.warn("[Reconciliation] [STATUS=PENDING] [DATE_MISMATCH] Fon='{}': Hedef={}, TEFAS={}.",
                    cleanCode, targetDate, tefasData.getPriceDate());
            return buildPendingDto(fund, targetDate, predictedReturn);
        }

        BigDecimal actualReturn = tefasData.getDailyReturn();

        BigDecimal errorDiff = predictedReturn.subtract(actualReturn).setScale(CALC_SCALE, RoundingMode.HALF_UP);
        BigDecimal absoluteError = errorDiff.abs().setScale(CALC_SCALE, RoundingMode.HALF_UP);

        LocalDateTime now = LocalDateTime.now(effectiveClock());

        ReconciliationResult savedResult = persistReconciliationInTransaction(
                fund, targetDate, predictedReturn, actualReturn, errorDiff, absoluteError);

        if (backtestCacheService != null) {
            try {
                backtestCacheService.evict(cleanCode);
            } catch (Exception e) {
                log.warn("[ReconciliationService] Backtest cache temizleme uyarisi: {}", e.getMessage());
            }
        }

        log.info("[ReconciliationService] Mutabakat tamamlandı: Fon='{}', Tarih={}, Tahmin=%{}, Gerçek=%{}, Sapma=%{}",
                cleanCode, targetDate,
                predictedReturn.multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP),
                actualReturn.multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP),
                errorDiff.multiply(BigDecimal.valueOf(100)).setScale(4, RoundingMode.HALF_UP));

        return ReconciliationDto.builder()
                .id(savedResult.getId())
                .fundCode(fund.getCode())
                .fundTitle(fund.getTitle())
                .date(targetDate)
                .predictedReturn(predictedReturn)
                .actualReturn(actualReturn)
                .errorDiff(errorDiff)
                .absoluteError(absoluteError)
                .isVerified(true)
                .verifiedAt(now)
                .build();
    }

    private ReconciliationResult persistReconciliationInTransaction(
            Fund fund,
            LocalDate targetDate,
            BigDecimal predictedReturn,
            BigDecimal actualReturn,
            BigDecimal errorDiff,
            BigDecimal absoluteError) {
        java.util.function.Supplier<ReconciliationResult> action = () -> {
            Optional<ReconciliationResult> existingRecord = reconciliationResultRepository
                    .findByFundIdAndDateWithFund(fund.getId(), targetDate);

            ReconciliationResult resultEntity;
            if (existingRecord.isPresent()) {
                resultEntity = existingRecord.get();
                resultEntity.setPredictedReturn(predictedReturn);
                resultEntity.setActualReturn(actualReturn);
                resultEntity.setErrorDiff(errorDiff);
                resultEntity.setAbsoluteError(absoluteError);
                resultEntity.setIsVerified(true);
            } else {
                resultEntity = ReconciliationResult.builder()
                        .fund(fund)
                        .date(targetDate)
                        .predictedReturn(predictedReturn)
                        .actualReturn(actualReturn)
                        .errorDiff(errorDiff)
                        .absoluteError(absoluteError)
                        .isVerified(true)
                        .build();
            }
            return reconciliationResultRepository.save(resultEntity);
        };

        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    /**
     * Tüm aktif fonlar için hedef işlem gününün toplu TEFAS mutabakatını yürütür.
     */
    public List<ReconciliationDto> reconcileAllActiveFunds(LocalDate targetDate) {
        log.info("[ReconciliationService] Tüm aktif fonlar için {} tarihli toplu mutabakat başlatılıyor...", targetDate);

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        List<ReconciliationDto> results = new ArrayList<>(activeFunds.size());

        for (Fund fund : activeFunds) {
            try {
                results.add(reconcileFund(fund.getCode(), targetDate));
            } catch (Exception e) {
                log.error("[ReconciliationService] Fon '{}' mutabakat hatası: {}", fund.getCode(), e.getMessage());
            }
        }

        log.info("[ReconciliationService] Toplu mutabakat tamamlandı. İşlenen fon: {}", results.size());
        return results;
    }

    /**
     * Fonun son {@code lastNDays} doğrulanmış mutabakat kaydı üzerinden MAE, RMSE ve yön doğruluğunu hesaplar.
     */
    public ReconciliationDto.PerformanceMetrics calculateMetrics(String fundCode, int lastNDays) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }

        Fund fund = fundRepository.findByCode(fundCode.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new IllegalArgumentException("Fon bulunamadı: " + fundCode));

        List<ReconciliationResult> records = reconciliationResultRepository.findByFundIdOrderByDateDesc(fund.getId())
                .stream()
                .filter(r -> Boolean.TRUE.equals(r.getIsVerified()) && r.getAbsoluteError() != null)
                .collect(Collectors.toList());

        if (lastNDays > 0 && records.size() > lastNDays) {
            records = records.subList(0, lastNDays);
        }

        if (records.isEmpty()) {
            return ReconciliationDto.PerformanceMetrics.builder()
                    .fundCode(fund.getCode())
                    .totalDays(0)
                    .mae(BigDecimal.ZERO)
                    .rmse(BigDecimal.ZERO)
                    .directionalAccuracy(BigDecimal.ZERO)
                    .build();
        }

        int count = records.size();
        BigDecimal totalAbsError = BigDecimal.ZERO;
        BigDecimal totalSquaredError = BigDecimal.ZERO;
        int correctDirectionDays = 0;

        for (ReconciliationResult r : records) {
            BigDecimal absErr = r.getAbsoluteError();
            totalAbsError = totalAbsError.add(absErr);

            BigDecimal errDiff = r.getErrorDiff() != null ? r.getErrorDiff() : absErr;
            totalSquaredError = totalSquaredError.add(errDiff.multiply(errDiff));

            BigDecimal pred = r.getPredictedReturn();
            BigDecimal act = r.getActualReturn();
            if (pred != null && act != null && pred.signum() == act.signum()) {
                correctDirectionDays++;
            }
        }

        // MAE = (1/N) * Σ|e_i|, RMSE = sqrt((1/N) * Σe_i^2)
        BigDecimal countBd = BigDecimal.valueOf(count);
        BigDecimal mae = totalAbsError.divide(countBd, CALC_SCALE, RoundingMode.HALF_UP);

        BigDecimal meanSquaredError = totalSquaredError.divide(countBd, MSE_SCALE, RoundingMode.HALF_UP);
        BigDecimal rmse = meanSquaredError.sqrt(new MathContext(12, RoundingMode.HALF_UP))
                .setScale(CALC_SCALE, RoundingMode.HALF_UP);

        BigDecimal directionalAccuracy = BigDecimal.valueOf(correctDirectionDays)
                .divide(countBd, 4, RoundingMode.HALF_UP);

        return ReconciliationDto.PerformanceMetrics.builder()
                .fundCode(fund.getCode())
                .totalDays(count)
                .mae(mae)
                .rmse(rmse)
                .directionalAccuracy(directionalAccuracy)
                .build();
    }

    private ReconciliationDto buildUnverifiedDto(Fund fund, LocalDate date) {
        return ReconciliationDto.builder()
                .fundCode(fund.getCode())
                .fundTitle(fund.getTitle())
                .date(date)
                .predictedReturn(BigDecimal.ZERO)
                .actualReturn(BigDecimal.ZERO)
                .errorDiff(BigDecimal.ZERO)
                .absoluteError(BigDecimal.ZERO)
                .isVerified(false)
                .verifiedAt(LocalDateTime.now(effectiveClock()))
                .build();
    }

    private ReconciliationDto buildPendingDto(Fund fund, LocalDate date, BigDecimal predicted) {
        return ReconciliationDto.builder()
                .fundCode(fund.getCode())
                .fundTitle(fund.getTitle())
                .date(date)
                .predictedReturn(predicted)
                .actualReturn(null)
                .errorDiff(null)
                .absoluteError(null)
                .isVerified(false)
                .verifiedAt(LocalDateTime.now(effectiveClock()))
                .build();
    }

    /**
     * İlgili günde canlı tahmin kaydı yoksa point-in-time snapshot, ağırlık kayması ve tarihsel
     * kapanışlarla net getiriyi geriye dönük kurgular; kapsama %50 altındaysa {@code null} döner.
     */
    BigDecimal reconstructPredictedReturn(Fund fund, LocalDate targetDate) {
        if (fundSnapshotRepository == null || holdingRepository == null) {
            log.warn("[ReconciliationService] Geriye dönük tahmin için repository bağımlılıkları eksik.");
            return null;
        }

        try {
            List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCodeAndDateBefore(
                    fund.getCode(), targetDate, PageRequest.of(0, 1));
            if (snapshots.isEmpty()) {
                log.info("[ReconciliationService] Fon '{}': {} tarihi öncesinde snapshot bulunamadı.",
                        fund.getCode(), targetDate);
                return null;
            }

            FundSnapshot snapshot = snapshots.get(0);
            List<Holding> holdings = holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId());
            if (holdings == null || holdings.isEmpty()) {
                return null;
            }

            LocalDate previousTradingDate = targetDate.minusDays(1);
            while (previousTradingDate.getDayOfWeek() == DayOfWeek.SATURDAY
                    || previousTradingDate.getDayOfWeek() == DayOfWeek.SUNDAY
                    || (marketHolidayRepository != null
                            && marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(previousTradingDate))) {
                previousTradingDate = previousTradingDate.minusDays(1);
            }
            LocalDate previousDate = previousTradingDate;
            long calendarDays = Math.max(1, ChronoUnit.DAYS.between(previousDate, targetDate));

            InstrumentClassificationService cls = classifier();
            Set<String> tickersToFetch = new LinkedHashSet<>();
            for (Holding h : holdings) {
                if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                    continue;
                }
                String ticker = InstrumentClassificationService.normalizeSymbolKey(h.getInstrument().getTicker());
                AssetClass assetClass = h.getInstrument().getAssetClass();
                String title = h.getInstrument().getTitle();
                if (cls.isNonTradableForEquityHistory(ticker, assetClass, title)) {
                    continue;
                }
                tickersToFetch.add(ticker);
                String underlying = cls.extractUnderlyingTicker(ticker, title);
                if (underlying != null && !underlying.isBlank()) {
                    tickersToFetch.add(underlying);
                }
            }
            List<String> tickers = new ArrayList<>(tickersToFetch);

            Map<String, BigDecimal> tickerReturns = new HashMap<>();
            Map<String, BigDecimal> previousClosesMap = new HashMap<>();
            boolean isToday = targetDate.equals(LocalDate.now(effectiveClock()));

            if (!isToday && historicalPriceProvider != null && !tickers.isEmpty()) {
                Map<String, Map<LocalDate, BigDecimal>> historyMap = historicalPriceProvider.getHistoricalClosesBatch(
                        tickers, previousDate.minusDays(7), targetDate);
                if (historyMap != null) {
                    for (String ticker : tickers) {
                        Map<LocalDate, BigDecimal> history = historyMap.get(ticker);
                        if (history != null && !history.isEmpty()) {
                            BigDecimal pCurr = history.getOrDefault(targetDate, findLatestCloseOnOrBefore(history, targetDate));
                            BigDecimal pPrev = history.getOrDefault(previousDate, findLatestCloseOnOrBefore(history, previousDate));
                            if (pPrev != null) {
                                previousClosesMap.put(ticker, pPrev);
                            }
                            if (pCurr != null && pPrev != null && pPrev.compareTo(BigDecimal.ZERO) > 0) {
                                BigDecimal r = pCurr.subtract(pPrev).divide(pPrev, CALC_SCALE, RoundingMode.HALF_UP);
                                tickerReturns.put(ticker, r);
                            }
                        }
                    }
                }
            } else if (isToday && priceService != null && !tickers.isEmpty()) {
                Map<String, MarketPriceDto> priceMap = priceService.getPrices(tickers);
                if (priceMap != null) {
                    for (Map.Entry<String, MarketPriceDto> entry : priceMap.entrySet()) {
                        if (entry.getValue() != null) {
                            String key = InstrumentClassificationService.normalizeSymbolKey(entry.getKey());
                            if (entry.getValue().getDailyChangeRatio() != null) {
                                tickerReturns.put(key, entry.getValue().getDailyChangeRatio());
                            }
                            BigDecimal prevClose = entry.getValue().getPreviousClose() != null
                                    ? entry.getValue().getPreviousClose()
                                    : entry.getValue().getCurrentPrice();
                            if (prevClose != null && prevClose.compareTo(BigDecimal.ZERO) > 0) {
                                previousClosesMap.put(key, prevClose);
                            }
                        }
                    }
                }
            }

            Map<UUID, BigDecimal> effectiveWeightMap = (weightDriftService != null)
                    ? weightDriftService.getOrCalculateEffectiveWeights(snapshot, holdings, targetDate, previousClosesMap)
                    : Collections.emptyMap();

            BigDecimal annualPolicyRate = effectivePolicyRate();
            BigDecimal grossReturn = BigDecimal.ZERO;
            BigDecimal coveredWeightSum = BigDecimal.ZERO;
            BigDecimal totalWeightSum = BigDecimal.ZERO;

            for (Holding h : holdings) {
                String ticker = h.getInstrument() != null ? h.getInstrument().getTicker() : null;
                String normalizedTicker = ticker != null ? InstrumentClassificationService.normalizeSymbolKey(ticker) : null;
                String title = h.getInstrument() != null ? h.getInstrument().getTitle() : null;
                AssetClass assetClass = h.getInstrument() != null ? h.getInstrument().getAssetClass() : AssetClass.EQUITY;
                BigDecimal weight = effectiveWeightMap.getOrDefault(h.getId(),
                        h.getWeightRatio() != null ? h.getWeightRatio() : BigDecimal.ZERO);
                boolean isShort = Boolean.TRUE.equals(h.getIsShort());
                totalWeightSum = totalWeightSum.add(weight.abs());

                BigDecimal r = BigDecimal.ZERO;
                boolean covered = false;
                if (cls.isMoneyMarketOrRepo(ticker, assetClass, title)) {
                    r = annualPolicyRate.multiply(BigDecimal.valueOf(calendarDays))
                            .divide(BigDecimal.valueOf(365), CALC_SCALE, RoundingMode.HALF_UP);
                    covered = true;
                } else if (cls.isBond(ticker, assetClass, title)) {
                    r = BigDecimal.ZERO;
                } else if (normalizedTicker != null && tickerReturns.containsKey(normalizedTicker)) {
                    r = tickerReturns.get(normalizedTicker);
                    covered = true;
                } else if (cls.isViopDerivative(ticker, assetClass, title)) {
                    String underlying = cls.extractUnderlyingTicker(ticker, title);
                    if (underlying != null && tickerReturns.containsKey(underlying)) {
                        r = tickerReturns.get(underlying);
                        covered = true;
                    }
                }

                if (covered) {
                    coveredWeightSum = coveredWeightSum.add(weight.abs());
                }

                if (isShort) {
                    r = r.negate();
                }
                grossReturn = grossReturn.add(weight.multiply(r));
            }

            if (!tickers.isEmpty() && totalWeightSum.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal coverage = coveredWeightSum.divide(totalWeightSum, 4, RoundingMode.HALF_UP);
                if (coverage.compareTo(new BigDecimal("0.5000")) < 0) {
                    log.warn("[ReconciliationService] Fon '{}' {} tarihli yeniden kurgulama kapsamasi cok dusuk (%{}), mutabakat muhurlenmedi.",
                            fund.getCode(), targetDate, coverage.multiply(BigDecimal.valueOf(100)));
                    return null;
                }
            }

            BigDecimal annualFee = fund.getAnnualFeeRatio() != null ? fund.getAnnualFeeRatio() : BigDecimal.ZERO;
            BigDecimal feeForPeriod = annualFee.multiply(BigDecimal.valueOf(calendarDays))
                    .divide(BigDecimal.valueOf(365), CALC_SCALE, RoundingMode.HALF_UP);

            return grossReturn.subtract(feeForPeriod).setScale(CALC_SCALE, RoundingMode.HALF_UP);

        } catch (Exception e) {
            log.warn("[ReconciliationService] Geriye dönük tahmin hatası: {}", e.getMessage());
            return null;
        }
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
}
