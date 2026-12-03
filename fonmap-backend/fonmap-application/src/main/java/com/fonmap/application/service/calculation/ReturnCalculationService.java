package com.fonmap.application.service.calculation;

import com.fonmap.application.service.calculation.dto.FundEstimateDto;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.domain.entity.EstimateDetail;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.domain.enums.ConfidenceLevel;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import com.fonmap.infrastructure.config.PolicyRateProperties;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.service.InstrumentClassificationService;
import com.fonmap.infrastructure.service.PriceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Seans içi canlı fon getiri ve tahmini birim fiyat hesaplama motoru.
 * Ağırlık kaymasıyla kalibre edilmiş pozisyon ağırlıklarını, canlı piyasa değişimlerini,
 * takvim günü bazlı repo/gider tahakkukunu ve aykırı değer korumasını uygular.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReturnCalculationService {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final BigDecimal CALENDAR_DAYS_IN_YEAR = BigDecimal.valueOf(365);
    private static final BigDecimal MAX_DAILY_DEVIATION = new BigDecimal("0.120000");
    private static final BigDecimal CLAMPED_DAILY_LIMIT = new BigDecimal("0.100000");
    private static final BigDecimal HIGH_CONFIDENCE_THRESHOLD = new BigDecimal("0.8500");
    private static final BigDecimal MEDIUM_CONFIDENCE_THRESHOLD = new BigDecimal("0.7000");

    private final FundRepository fundRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final HoldingRepository holdingRepository;
    private final EstimateRunRepository estimateRunRepository;
    private final EstimateDetailRepository estimateDetailRepository;
    private final PriceService priceService;
    private final WeightDriftService weightDriftService;
    private final TefasClient tefasClient;

    @Autowired(required = false)
    private InstrumentClassificationService classificationService = new InstrumentClassificationService();

    @Autowired(required = false)
    private PolicyRateProperties policyRateProperties = new PolicyRateProperties();

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private Clock clock = Clock.system(ISTANBUL_ZONE);

    @Autowired(required = false)
    private MarketHolidayRepository marketHolidayRepository;

    public void setConfiguredPolicyRate(BigDecimal configuredPolicyRate) {
        this.policyRateProperties = new PolicyRateProperties(configuredPolicyRate);
    }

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
     * Belirtilen fonun en güncel portföy snapshot'ı üzerinden seans içi tahmini getiriyi hesaplar ve kaydeder.
     */
    public FundEstimateDto calculateAndSave(String fundCode) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }

        String cleanCode = fundCode.trim().toUpperCase(Locale.ROOT);

        Fund fund = fundRepository.findByCode(cleanCode)
                .orElseThrow(() -> new IllegalArgumentException("Fon veritabanında bulunamadı: " + cleanCode));

        List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCode(cleanCode, PageRequest.of(0, 1));
        if (snapshots.isEmpty()) {
            throw new IllegalStateException("Fon '" + cleanCode + "' için henüz bir portföy snapshot kaydı bulunmuyor.");
        }

        return calculateAndSave(snapshots.get(0));
    }

    /**
     * Verilen snapshot için brüt getiri, günlük gider payı, kapsama oranı ve güven seviyesini hesaplayıp
     * {@code EstimateRun} ile {@code EstimateDetail} kayıtlarını veritabanına yazar.
     */
    public FundEstimateDto calculateAndSave(FundSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Snapshot boş olamaz.");
        }

        Fund fund = snapshot.getFund();
        if (fund == null || fund.isDeleted()) {
            throw new IllegalArgumentException("Arşivlenmiş veya geçersiz fon için tahmin hesaplanamaz.");
        }
        UUID snapshotId = snapshot.getId();

        List<Holding> holdings = holdingRepository.findBySnapshotIdWithInstrument(snapshotId);
        if (holdings.isEmpty()) {
            log.warn("[ReturnCalculationService] Snapshot {} için holding kaydı bulunamadı.", snapshotId);
            return buildEmptyEstimateDto(fund);
        }

        LocalDate today = LocalDate.now(effectiveClock());
        long calendarDays = calculateCalendarDaysSincePreviousTradingDay(today);
        Map<UUID, BigDecimal> effectiveWeightMap = weightDriftService.getOrCalculateEffectiveWeights(snapshot, holdings, today);

        InstrumentClassificationService cls = classifier();
        Set<String> allTickersToFetch = new LinkedHashSet<>();
        for (Holding h : holdings) {
            if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                continue;
            }
            String ticker = InstrumentClassificationService.normalizeSymbolKey(h.getInstrument().getTicker());
            AssetClass assetClass = h.getInstrument().getAssetClass();
            String title = h.getInstrument().getTitle();
            if (cls.isMoneyMarketOrRepo(ticker, assetClass, title) || cls.isBond(ticker, assetClass, title)) {
                continue;
            }
            allTickersToFetch.add(ticker);
            String underlying = cls.extractUnderlyingTicker(ticker, title);
            if (underlying != null && !underlying.isBlank()) {
                allTickersToFetch.add(underlying);
            }
        }

        Map<String, MarketPriceDto> livePriceMap = allTickersToFetch.isEmpty()
                ? Collections.emptyMap()
                : priceService.getPrices(new ArrayList<>(allTickersToFetch));
        if (livePriceMap == null) {
            livePriceMap = Collections.emptyMap();
        }

        BigDecimal annualPolicyRate = effectivePolicyRate();
        BigDecimal grossReturnRaw = BigDecimal.ZERO;
        BigDecimal coveredWeightSum = BigDecimal.ZERO;
        BigDecimal totalEffectiveWeightSum = BigDecimal.ZERO;

        List<EstimateDetail> detailEntityList = new ArrayList<>(holdings.size());
        List<FundEstimateDto.EstimateDetailItem> detailDtoList = new ArrayList<>(holdings.size());

        for (Holding holding : holdings) {
            BigDecimal effectiveWeight = effectiveWeightMap.getOrDefault(holding.getId(),
                    holding.getWeightRatio() != null ? holding.getWeightRatio() : BigDecimal.ZERO);

            totalEffectiveWeightSum = totalEffectiveWeightSum.add(effectiveWeight.abs());

            String ticker = holding.getInstrument() != null ? holding.getInstrument().getTicker() : "UNKNOWN";
            String normalizedTicker = ticker != null ? InstrumentClassificationService.normalizeSymbolKey(ticker) : "UNKNOWN";
            String title = holding.getInstrument() != null ? holding.getInstrument().getTitle() : ticker;
            AssetClass assetClass = holding.getInstrument() != null ? holding.getInstrument().getAssetClass() : AssetClass.EQUITY;
            boolean isShort = Boolean.TRUE.equals(holding.getIsShort());

            MarketPriceDto priceDto = livePriceMap.get(normalizedTicker);
            BigDecimal assetReturn;
            boolean isCovered;

            if (cls.isMoneyMarketOrRepo(ticker, assetClass, title)) {
                // Para piyasası / repo getirisi: yıllık politika faizi * takvim günü / 365
                assetReturn = annualPolicyRate.multiply(BigDecimal.valueOf(calendarDays))
                        .divide(CALENDAR_DAYS_IN_YEAR, 6, RoundingMode.HALF_UP);
                isCovered = true;
            } else if (cls.isBond(ticker, assetClass, title)) {
                assetReturn = BigDecimal.ZERO;
                isCovered = false;
            } else if (priceDto != null && priceDto.getDailyChangeRatio() != null) {
                assetReturn = priceDto.getDailyChangeRatio();
                isCovered = true;
            } else if (cls.isViopDerivative(ticker, assetClass, title)) {
                String underlyingTicker = cls.extractUnderlyingTicker(ticker, title);
                MarketPriceDto underlyingPrice = underlyingTicker != null ? livePriceMap.get(underlyingTicker) : null;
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
            BigDecimal rawContribution = effectiveWeight.multiply(effectiveAssetReturn);
            grossReturnRaw = grossReturnRaw.add(rawContribution);

            BigDecimal roundedContribution = rawContribution.setScale(6, RoundingMode.HALF_UP);

            detailDtoList.add(FundEstimateDto.EstimateDetailItem.builder()
                    .ticker(ticker)
                    .title(title)
                    .effectiveWeight(effectiveWeight.setScale(4, RoundingMode.HALF_UP))
                    .assetReturn(assetReturn.setScale(6, RoundingMode.HALF_UP))
                    .weightedContribution(roundedContribution)
                    .isShort(isShort)
                    .assetClass(assetClass != null ? assetClass.name() : AssetClass.EQUITY.name())
                    .build());

            detailEntityList.add(EstimateDetail.builder()
                    .instrument(holding.getInstrument())
                    .effectiveWeight(effectiveWeight.setScale(6, RoundingMode.HALF_UP))
                    .isShort(isShort)
                    .assetReturn(assetReturn.setScale(6, RoundingMode.HALF_UP))
                    .weightedContribution(roundedContribution)
                    .build());
        }

        // Net getiri = Σ(w_i * r_i) - (yıllıkYönetimÜcreti * takvimGünü / 365)
        BigDecimal grossReturnSum = grossReturnRaw.setScale(6, RoundingMode.HALF_UP);
        BigDecimal annualFee = fund.getAnnualFeeRatio() != null ? fund.getAnnualFeeRatio() : BigDecimal.ZERO;
        BigDecimal dailyFee = annualFee.multiply(BigDecimal.valueOf(calendarDays))
                .divide(CALENDAR_DAYS_IN_YEAR, 6, RoundingMode.HALF_UP);
        BigDecimal netEstimatedReturn = grossReturnRaw.subtract(dailyFee).setScale(6, RoundingMode.HALF_UP);

        // Hatalı veri kaynaklı aşırı sapmaları önlemek için ±%12 eşiği aşılırsa ±%10'a klemplenir.
        boolean isOutlier = netEstimatedReturn.abs().compareTo(MAX_DAILY_DEVIATION) > 0;
        if (isOutlier) {
            log.warn("[FINANCIAL_OUTLIER_DETECTED] Fon '{}' günlük tahmini (%{}) ±%12 sınırını aştı, klemplendi.",
                    fund.getCode(),
                    netEstimatedReturn.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP));
            netEstimatedReturn = netEstimatedReturn.compareTo(BigDecimal.ZERO) > 0
                    ? CLAMPED_DAILY_LIMIT
                    : CLAMPED_DAILY_LIMIT.negate();
        }

        BigDecimal coverageRatio = BigDecimal.ZERO;
        if (totalEffectiveWeightSum.compareTo(BigDecimal.ZERO) > 0) {
            coverageRatio = coveredWeightSum.divide(totalEffectiveWeightSum, 4, RoundingMode.HALF_UP);
        }

        ConfidenceLevel confidenceLevel;
        if (Boolean.TRUE.equals(snapshot.getIsSuspicious()) || isOutlier) {
            confidenceLevel = ConfidenceLevel.LOW;
        } else if (coverageRatio.compareTo(HIGH_CONFIDENCE_THRESHOLD) >= 0) {
            confidenceLevel = ConfidenceLevel.HIGH;
        } else if (coverageRatio.compareTo(MEDIUM_CONFIDENCE_THRESHOLD) >= 0) {
            confidenceLevel = ConfidenceLevel.MEDIUM;
        } else {
            confidenceLevel = ConfidenceLevel.LOW;
        }

        LocalDateTime calculationTime = LocalDateTime.now(effectiveClock());

        EstimateRun estimateRun = EstimateRun.builder()
                .fund(fund)
                .snapshot(snapshot)
                .estimatedReturn(netEstimatedReturn)
                .coverageRatio(coverageRatio)
                .confidenceLevel(confidenceLevel)
                .calculatedAt(calculationTime)
                .build();

        EstimateRun savedRun = persistEstimateInTransaction(estimateRun, detailEntityList);

        log.info("[ReturnCalculationService] Fon '{}' getiri hesaplandı: Net=%{}, Brüt=%{}, Kapsama=%{}, Güven={}",
                fund.getCode(),
                netEstimatedReturn.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP),
                grossReturnSum.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP),
                coverageRatio.multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP),
                confidenceLevel);

        BigDecimal currentPrice = null;
        BigDecimal estimatedPrice = null;
        try {
            Optional<TefasFundDto> tefasOpt = tefasClient.fetchLatestFundPrice(fund.getCode());
            if (tefasOpt.isPresent() && tefasOpt.get().getUnitPrice() != null) {
                currentPrice = tefasOpt.get().getUnitPrice();
                estimatedPrice = currentPrice.multiply(BigDecimal.ONE.add(netEstimatedReturn))
                        .setScale(6, RoundingMode.HALF_UP);
            }
        } catch (Exception e) {
            log.debug("[ReturnCalculationService] TEFAS resmi fiyatı sorgulanamadı: {}", e.getMessage());
        }

        return FundEstimateDto.builder()
                .estimateRunId(savedRun.getId())
                .fundCode(fund.getCode())
                .fundTitle(fund.getTitle())
                .currentPrice(currentPrice)
                .estimatedPrice(estimatedPrice)
                .estimatedReturn(netEstimatedReturn)
                .grossReturn(grossReturnSum)
                .dailyFee(dailyFee)
                .coverageRatio(coverageRatio)
                .confidenceLevel(confidenceLevel)
                .isOutlierClamped(isOutlier)
                .calculatedAt(calculationTime)
                .details(detailDtoList)
                .build();
    }

    private EstimateRun persistEstimateInTransaction(EstimateRun estimateRun, List<EstimateDetail> detailEntityList) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> saveRunAndDetails(estimateRun, detailEntityList));
        }
        return saveRunAndDetails(estimateRun, detailEntityList);
    }

    private EstimateRun saveRunAndDetails(EstimateRun estimateRun, List<EstimateDetail> detailEntityList) {
        EstimateRun savedRun = estimateRunRepository.save(estimateRun);
        for (EstimateDetail detail : detailEntityList) {
            detail.setEstimateRun(savedRun);
        }
        estimateDetailRepository.saveAll(detailEntityList);
        return savedRun;
    }

    /**
     * Önceki işlem gününden bugüne geçen takvim günü sayısını (hafta sonu ve resmi tatiller dahil) hesaplar.
     */
    private long calculateCalendarDaysSincePreviousTradingDay(LocalDate today) {
        LocalDate prev = today.minusDays(1);
        int guard = 0;
        while (guard < 15 && (prev.getDayOfWeek() == DayOfWeek.SATURDAY
                || prev.getDayOfWeek() == DayOfWeek.SUNDAY
                || (marketHolidayRepository != null
                        && marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(prev)))) {
            prev = prev.minusDays(1);
            guard++;
        }
        return Math.max(1L, ChronoUnit.DAYS.between(prev, today));
    }

    private FundEstimateDto buildEmptyEstimateDto(Fund fund) {
        return FundEstimateDto.builder()
                .fundCode(fund != null ? fund.getCode() : "UNKNOWN")
                .fundTitle(fund != null ? fund.getTitle() : "Unknown Fund")
                .estimatedReturn(BigDecimal.ZERO)
                .grossReturn(BigDecimal.ZERO)
                .dailyFee(BigDecimal.ZERO)
                .coverageRatio(BigDecimal.ZERO)
                .confidenceLevel(ConfidenceLevel.LOW)
                .isOutlierClamped(false)
                .calculatedAt(LocalDateTime.now(effectiveClock()))
                .details(Collections.emptyList())
                .build();
    }
}
