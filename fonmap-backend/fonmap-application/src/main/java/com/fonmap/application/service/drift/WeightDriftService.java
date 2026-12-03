package com.fonmap.application.service.drift;

import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.domain.entity.DailyHoldingDrift;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.client.HistoricalPriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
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
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Portföy rapor tarihinden (t0) önceki kapanışa (t-1) kadar oluşan fiyat hareketlerine göre
 * pozisyonların fiili portföy ağırlıklarını (weight drift) hesaplar ve günlük olarak kalıcılaştırır.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WeightDriftService {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final int CALC_SCALE = 10;
    private static final int FINAL_SCALE = 6;
    private static final BigDecimal MIN_SAFE_NAV_RATIO = new BigDecimal("0.05");

    private final HoldingRepository holdingRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final PriceService priceService;

    @Autowired(required = false)
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;

    @Autowired(required = false)
    private HistoricalPriceProvider historicalPriceProvider;

    @Autowired(required = false)
    private MarketHolidayRepository marketHolidayRepository;

    @Autowired(required = false)
    private InstrumentClassificationService classificationService = new InstrumentClassificationService();

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private Clock clock = Clock.system(ISTANBUL_ZONE);

    private InstrumentClassificationService classifier() {
        return classificationService != null ? classificationService : new InstrumentClassificationService();
    }

    private Clock effectiveClock() {
        return clock != null ? clock : Clock.system(ISTANBUL_ZONE);
    }

    /**
     * Verilen pozisyonlar için güncel kapanış fiyatlarını çekerek ağırlık kayması (weight drift) hesaplar.
     */
    public List<DriftedHoldingDto> calculateDrift(List<Holding> holdings) {
        if (holdings == null || holdings.isEmpty()) {
            log.warn("[WeightDriftService] İşlenecek holding listesi boş.");
            return Collections.emptyList();
        }

        InstrumentClassificationService cls = classifier();
        Set<String> tickersToFetch = new LinkedHashSet<>();

        for (Holding h : holdings) {
            if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                continue;
            }
            String ticker = h.getInstrument().getTicker().trim().toUpperCase(Locale.ROOT);
            AssetClass assetClass = h.getInstrument().getAssetClass();
            String title = h.getInstrument().getTitle();

            if (cls.isNonPriceDriftedAsset(ticker, assetClass, title)) {
                continue;
            }

            if (cls.isViopDerivative(ticker, assetClass, title)) {
                String underlying = cls.extractUnderlyingTicker(ticker, title);
                if (underlying != null && !underlying.isBlank()) {
                    tickersToFetch.add(InstrumentClassificationService.normalizeSymbolKey(underlying));
                } else {
                    tickersToFetch.add(InstrumentClassificationService.normalizeSymbolKey(ticker));
                }
            } else {
                tickersToFetch.add(InstrumentClassificationService.normalizeSymbolKey(ticker));
            }
        }

        Map<String, BigDecimal> previousCloses = new HashMap<>();
        if (!tickersToFetch.isEmpty()) {
            Map<String, MarketPriceDto> priceMap = priceService.getPrices(new ArrayList<>(tickersToFetch));
            if (priceMap != null) {
                for (Map.Entry<String, MarketPriceDto> entry : priceMap.entrySet()) {
                    if (entry.getValue() != null) {
                        BigDecimal close = entry.getValue().getPreviousClose() != null
                                ? entry.getValue().getPreviousClose()
                                : entry.getValue().getCurrentPrice();
                        if (close != null && close.compareTo(BigDecimal.ZERO) > 0) {
                            previousCloses.put(InstrumentClassificationService.normalizeSymbolKey(entry.getKey()), close);
                        }
                    }
                }
            }
        }

        return calculateDriftWithPreviousCloses(holdings, previousCloses);
    }

    /**
     * Verilen önceki kapanış fiyatlarıyla her pozisyon için büyüme çarpanı (G_i = P_t-1 / P_t0)
     * ve normalize ağırlık (w_i(t) = w_i(t0) * G_i / NAV_ratio) hesaplar; short pozisyonlarda
     * fiyat artışı NAV çarpanını ters yönde etkiler.
     */
    public List<DriftedHoldingDto> calculateDriftWithPreviousCloses(
            List<Holding> holdings, Map<String, BigDecimal> previousCloses) {
        if (holdings == null || holdings.isEmpty()) {
            return Collections.emptyList();
        }

        InstrumentClassificationService cls = classifier();
        List<DriftedHoldingDto> intermediateList = new ArrayList<>(holdings.size());
        BigDecimal navRatio = BigDecimal.ONE;

        for (Holding holding : holdings) {
            String ticker = holding.getInstrument() != null ? holding.getInstrument().getTicker() : "UNKNOWN";
            String title = holding.getInstrument() != null ? holding.getInstrument().getTitle() : null;
            String isin = holding.getInstrument() != null ? holding.getInstrument().getIsinCode() : null;
            AssetClass assetClass = holding.getInstrument() != null ? holding.getInstrument().getAssetClass() : AssetClass.EQUITY;
            BigDecimal initialWeight = holding.getWeightRatio() != null ? holding.getWeightRatio() : BigDecimal.ZERO;
            BigDecimal reportPrice = holding.getReportPrice();
            boolean isShort = Boolean.TRUE.equals(holding.getIsShort());

            boolean isViop = cls.isViopDerivative(ticker, assetClass, title);
            boolean nonDrifted = cls.isNonPriceDriftedAsset(ticker, assetClass, title);
            BigDecimal previousClose = null;
            BigDecimal priceRatio = BigDecimal.ONE;

            if (!nonDrifted && previousCloses != null && ticker != null) {
                String normalizedTicker = InstrumentClassificationService.normalizeSymbolKey(ticker);
                previousClose = previousCloses.get(normalizedTicker);
                if (previousClose == null) {
                    previousClose = previousCloses.get(ticker.trim().toUpperCase(Locale.ROOT));
                }
                if (previousClose == null && isViop) {
                    String underlying = cls.extractUnderlyingTicker(ticker, title);
                    if (underlying != null) {
                        previousClose = previousCloses.get(InstrumentClassificationService.normalizeSymbolKey(underlying));
                    }
                }
                BigDecimal candidateRatio = calculatePriceRatio(reportPrice, previousClose);
                // VIOP kontrat büyüklüğü (100x) ile spot fiyat ölçeği uyuşmazsa ağırlık çökmesini engelle
                if (isViop && (candidateRatio.compareTo(new BigDecimal("0.30")) < 0
                        || candidateRatio.compareTo(new BigDecimal("3.00")) > 0)) {
                    log.debug("[WeightDriftService] VIOP '{}' spot/kontrat ölçek uyuşmazlığı tespit edildi (oran={}), ağırlık korundu.",
                            ticker, candidateRatio);
                    priceRatio = BigDecimal.ONE;
                } else {
                    priceRatio = candidateRatio;
                }
            }

            BigDecimal navDelta = isShort
                    ? initialWeight.multiply(BigDecimal.ONE.subtract(priceRatio))
                    : initialWeight.multiply(priceRatio.subtract(BigDecimal.ONE));
            navRatio = navRatio.add(navDelta);

            BigDecimal unnormalizedExposure = initialWeight.multiply(priceRatio);

            DriftedHoldingDto dto = DriftedHoldingDto.builder()
                    .holdingId(holding.getId())
                    .ticker(ticker)
                    .isinCode(isin)
                    .initialWeight(initialWeight)
                    .reportPrice(reportPrice)
                    .previousClose(previousClose)
                    .growthFactor(priceRatio.setScale(FINAL_SCALE, RoundingMode.HALF_UP))
                    .effectiveWeight(unnormalizedExposure)
                    .isShort(isShort)
                    .build();

            intermediateList.add(dto);
        }

        if (navRatio.compareTo(MIN_SAFE_NAV_RATIO) >= 0) {
            for (DriftedHoldingDto dto : intermediateList) {
                BigDecimal scaledWeight = dto.getEffectiveWeight()
                        .divide(navRatio, FINAL_SCALE, RoundingMode.HALF_UP);
                dto.setEffectiveWeight(scaledWeight);
            }
        } else {
            log.warn("[WeightDriftService] Hesaplanan NAV çarpanı güvenli sınırın altında ({}), başlangıç ağırlıkları korundu.",
                    navRatio.setScale(4, RoundingMode.HALF_UP));
            for (DriftedHoldingDto dto : intermediateList) {
                dto.setEffectiveWeight(dto.getInitialWeight().setScale(FINAL_SCALE, RoundingMode.HALF_UP));
            }
        }

        log.debug("[WeightDriftService] {} pozisyon için ağırlık kayması hesaplandı. NAV çarpanı: {}",
                intermediateList.size(), navRatio.setScale(4, RoundingMode.HALF_UP));

        return intermediateList;
    }

    public Map<UUID, BigDecimal> calculateEffectiveWeightMap(List<Holding> holdings) {
        List<DriftedHoldingDto> driftList = calculateDrift(holdings);
        Map<UUID, BigDecimal> map = new HashMap<>(driftList.size());
        for (DriftedHoldingDto dto : driftList) {
            if (dto.getHoldingId() != null) {
                map.put(dto.getHoldingId(), dto.getEffectiveWeight());
            }
        }
        return map;
    }

    public List<DriftedHoldingDto> calculateDriftForSnapshot(UUID snapshotId) {
        if (snapshotId == null) {
            throw new IllegalArgumentException("Snapshot ID boş olamaz.");
        }
        List<Holding> holdings = holdingRepository.findBySnapshotIdWithInstrument(snapshotId);
        return calculateDrift(holdings);
    }

    public List<DriftedHoldingDto> calculateDriftForLatestFundSnapshot(String fundCode) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCode(
                fundCode.trim().toUpperCase(Locale.ROOT), PageRequest.of(0, 1));
        if (snapshots.isEmpty()) {
            log.warn("[WeightDriftService] Fon '{}' için snapshot bulunamadı.", fundCode);
            return Collections.emptyList();
        }
        return calculateDriftForSnapshot(snapshots.get(0).getId());
    }

    public List<DriftedHoldingDto> calibrateAndSaveDriftForSnapshot(UUID snapshotId, LocalDate driftDate) {
        if (snapshotId == null) {
            throw new IllegalArgumentException("Snapshot ID boş olamaz.");
        }
        Optional<FundSnapshot> snapshotOpt = fundSnapshotRepository.findByIdWithFund(snapshotId);
        if (snapshotOpt.isEmpty()) {
            log.warn("[WEIGHT_DRIFT] [STATUS=SKIPPED] Aktif Snapshot={} bulunamadı.", snapshotId);
            return Collections.emptyList();
        }
        return calibrateAndSaveDriftForSnapshot(snapshotOpt.get(), driftDate);
    }

    /**
     * Belirtilen snapshot ve işlem günü için ağırlık kaymasını hesaplayıp {@code daily_holding_drifts} tablosuna yazar.
     */
    public List<DriftedHoldingDto> calibrateAndSaveDriftForSnapshot(FundSnapshot snapshot, LocalDate driftDate) {
        if (snapshot == null || snapshot.getId() == null) {
            throw new IllegalArgumentException("Snapshot boş olamaz.");
        }
        if (snapshot.getFund() != null && snapshot.getFund().isDeleted()) {
            log.warn("[WEIGHT_DRIFT] [STATUS=SKIPPED] Snapshot={} arşivlenmiş fona ait.", snapshot.getId());
            return Collections.emptyList();
        }
        LocalDate targetDate = (driftDate != null) ? driftDate : LocalDate.now(effectiveClock());

        List<Holding> holdings = holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId());
        if (holdings.isEmpty()) {
            log.warn("[WEIGHT_DRIFT] [STATUS=SKIPPED] Snapshot={} için holding bulunamadı.", snapshot.getId());
            return Collections.emptyList();
        }

        long startMs = System.currentTimeMillis();
        List<DriftedHoldingDto> driftList = calculateDrift(holdings);

        persistDriftsInTransaction(snapshot, holdings, driftList, targetDate, startMs);
        return driftList;
    }

    public List<DriftedHoldingDto> calibrateAndSaveDriftForLatestFundSnapshot(String fundCode, LocalDate driftDate) {
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCode(
                fundCode.trim().toUpperCase(Locale.ROOT), PageRequest.of(0, 1));
        if (snapshots.isEmpty()) {
            log.warn("[WEIGHT_DRIFT] [STATUS=SKIPPED] Fon '{}' için snapshot bulunamadı.", fundCode);
            return Collections.emptyList();
        }
        return calibrateAndSaveDriftForSnapshot(snapshots.get(0), driftDate);
    }

    public Map<UUID, BigDecimal> getOrCalculateEffectiveWeights(
            FundSnapshot snapshot, List<Holding> holdings, LocalDate driftDate) {
        return getOrCalculateEffectiveWeights(snapshot, holdings, driftDate, null);
    }

    /**
     * İlgili gün için kaydedilmiş efektif ağırlıkları döner; kayıt yoksa tarihsel veya canlı kapanışlarla
     * hesaplayıp veritabanına yazar.
     */
    public Map<UUID, BigDecimal> getOrCalculateEffectiveWeights(
            FundSnapshot snapshot,
            List<Holding> holdings,
            LocalDate driftDate,
            Map<String, BigDecimal> precalculatedPreviousCloses) {
        if (snapshot == null) {
            return Collections.emptyMap();
        }
        LocalDate targetDate = (driftDate != null) ? driftDate : LocalDate.now(effectiveClock());

        if (dailyHoldingDriftRepository != null && snapshot.getId() != null) {
            try {
                List<DailyHoldingDrift> cachedDrifts = dailyHoldingDriftRepository
                        .findBySnapshotIdAndDriftDateWithHolding(snapshot.getId(), targetDate);
                if (!cachedDrifts.isEmpty()) {
                    Map<UUID, BigDecimal> weightMap = new HashMap<>(cachedDrifts.size());
                    for (DailyHoldingDrift d : cachedDrifts) {
                        weightMap.put(d.getHolding().getId(), d.getEffectiveWeight());
                    }
                    return weightMap;
                }
            } catch (Exception e) {
                log.warn("[WEIGHT_DRIFT] Kalibre edilmiş ağırlık okunurken uyarı: {}", e.getMessage());
            }
        }

        List<Holding> activeHoldings = holdings;
        if ((activeHoldings == null || activeHoldings.isEmpty()) && snapshot.getId() != null) {
            activeHoldings = holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId());
        }
        if (activeHoldings == null || activeHoldings.isEmpty()) {
            return Collections.emptyMap();
        }

        long startMs = System.currentTimeMillis();
        List<DriftedHoldingDto> calculatedList;
        LocalDate today = LocalDate.now(effectiveClock());

        if (precalculatedPreviousCloses != null && !precalculatedPreviousCloses.isEmpty()) {
            calculatedList = calculateDriftWithPreviousCloses(activeHoldings, precalculatedPreviousCloses);
        } else if (targetDate.isBefore(today) && historicalPriceProvider != null) {
            LocalDate previousTradingDate = findPreviousTradingDate(targetDate);
            InstrumentClassificationService cls = classifier();
            Set<String> tickersToFetch = new LinkedHashSet<>();

            for (Holding h : activeHoldings) {
                if (h.getInstrument() == null || h.getInstrument().getTicker() == null) {
                    continue;
                }
                String ticker = h.getInstrument().getTicker().trim().toUpperCase(Locale.ROOT);
                AssetClass ac = h.getInstrument().getAssetClass();
                String title = h.getInstrument().getTitle();
                if (cls.isNonPriceDriftedAsset(ticker, ac, title)) {
                    continue;
                }
                if (cls.isViopDerivative(ticker, ac, title)) {
                    String underlying = cls.extractUnderlyingTicker(ticker, title);
                    tickersToFetch.add(underlying != null ? underlying : ticker);
                } else {
                    tickersToFetch.add(ticker);
                }
            }

            Map<String, BigDecimal> resolvedCloses = new HashMap<>();
            if (!tickersToFetch.isEmpty()) {
                Map<String, Map<LocalDate, BigDecimal>> historyMap = historicalPriceProvider.getHistoricalClosesBatch(
                        new ArrayList<>(tickersToFetch), previousTradingDate.minusDays(7), previousTradingDate);
                if (historyMap != null) {
                    for (String ticker : tickersToFetch) {
                        Map<LocalDate, BigDecimal> tickerHist = historyMap.get(ticker);
                        BigDecimal pPrev = findLatestCloseOnOrBefore(tickerHist, previousTradingDate);
                        if (pPrev != null) {
                            resolvedCloses.put(ticker, pPrev);
                        }
                    }
                }
            }
            calculatedList = calculateDriftWithPreviousCloses(activeHoldings, resolvedCloses);
        } else {
            calculatedList = calculateDrift(activeHoldings);
        }

        persistDriftsInTransaction(snapshot, activeHoldings, calculatedList, targetDate, startMs);

        Map<UUID, BigDecimal> weightMap = new HashMap<>(calculatedList.size());
        for (DriftedHoldingDto dto : calculatedList) {
            if (dto.getHoldingId() != null) {
                weightMap.put(dto.getHoldingId(), dto.getEffectiveWeight());
            }
        }
        return weightMap;
    }

    public Map<UUID, BigDecimal> getOrCalculateEffectiveWeights(FundSnapshot snapshot, LocalDate driftDate) {
        return getOrCalculateEffectiveWeights(snapshot, null, driftDate, null);
    }

    private void persistDriftsInTransaction(
            FundSnapshot snapshot,
            List<Holding> holdings,
            List<DriftedHoldingDto> driftList,
            LocalDate targetDate,
            long startMs) {
        if (dailyHoldingDriftRepository == null || snapshot.getId() == null || snapshot.getFund() == null) {
            return;
        }

        final String fundCode = snapshot.getFund().getCode();

        Runnable saveAction = () -> {
            dailyHoldingDriftRepository.deleteBySnapshotIdAndDriftDate(snapshot.getId(), targetDate);

            Map<UUID, Holding> holdingMap = holdings.stream()
                    .filter(h -> h.getId() != null)
                    .collect(Collectors.toMap(Holding::getId, Function.identity(), (a, b) -> a));

            List<DailyHoldingDrift> entities = new ArrayList<>(driftList.size());
            for (DriftedHoldingDto dto : driftList) {
                Holding holding = holdingMap.get(dto.getHoldingId());
                if (holding != null) {
                    entities.add(DailyHoldingDrift.builder()
                            .fund(snapshot.getFund())
                            .snapshot(snapshot)
                            .holding(holding)
                            .driftDate(targetDate)
                            .initialWeight(dto.getInitialWeight())
                            .growthFactor(dto.getGrowthFactor())
                            .effectiveWeight(dto.getEffectiveWeight())
                            .previousClose(dto.getPreviousClose())
                            .build());
                }
            }

            dailyHoldingDriftRepository.saveAll(entities);
            long elapsedMs = System.currentTimeMillis() - startMs;
            log.info("[WEIGHT_DRIFT] [STATUS=SUCCESS] Fon='{}' | Snapshot={} | Tarih={} | {} ağırlık kaydedildi ({} ms).",
                    fundCode, snapshot.getId(), targetDate, entities.size(), elapsedMs);
        };

        try {
            if (transactionTemplate != null) {
                transactionTemplate.executeWithoutResult(status -> saveAction.run());
            } else {
                saveAction.run();
            }
        } catch (Exception e) {
            log.error("[WEIGHT_DRIFT] [STATUS=ERROR] Snapshot={} ağırlık kayması kaydedilirken hata: {}",
                    snapshot.getId(), e.getMessage(), e);
            throw new IllegalStateException("Ağırlık kayması veritabanına kaydedilemedi: " + e.getMessage(), e);
        }
    }

    private LocalDate findPreviousTradingDate(LocalDate date) {
        LocalDate prev = date.minusDays(1);
        while (prev.getDayOfWeek() == DayOfWeek.SATURDAY
                || prev.getDayOfWeek() == DayOfWeek.SUNDAY
                || (marketHolidayRepository != null
                        && marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(prev))) {
            prev = prev.minusDays(1);
        }
        return prev;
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

    private BigDecimal calculatePriceRatio(BigDecimal reportPrice, BigDecimal previousClose) {
        if (reportPrice == null || reportPrice.compareTo(BigDecimal.ZERO) <= 0
                || previousClose == null || previousClose.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ONE;
        }
        try {
            return previousClose.divide(reportPrice, CALC_SCALE, RoundingMode.HALF_UP);
        } catch (Exception e) {
            log.warn("[WeightDriftService] Fiyat çarpanı hesaplama hatası: reportPrice={}, previousClose={}.",
                    reportPrice, previousClose);
            return BigDecimal.ONE;
        }
    }
}
