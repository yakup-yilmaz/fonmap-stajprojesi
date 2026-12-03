package com.fonmap.api.controller;

import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.application.service.calculation.dto.FundEstimateDto;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.event.PdfReportImportedEvent;
import com.fonmap.domain.entity.EstimateDetail;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.enums.ConfidenceLevel;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Canlı seans içi tahmini TL fiyatı, getiri yüzdesi, lider/baskılayan hisseler ve gün içi grafik zaman serisi.
 */
@RestController
@RequestMapping("/api/v1/estimates")
@Slf4j
@Tag(name = "2. Canlı Tahminler (Estimate Controller)", description = "Anlık tahmini TL fiyatı, getiri yüzdesi ve günün lider/baskılayan hisseleri")
@RequiredArgsConstructor
public class EstimateController {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final long CACHE_TTL_MS = 30_000;

    private final FundRepository fundRepository;
    private final EstimateRunRepository estimateRunRepository;
    private final ReturnCalculationService returnCalculationService;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final EstimateDetailRepository estimateDetailRepository;
    private final TefasClient tefasClient;

    @Autowired(required = false)
    private Clock clock = Clock.system(ISTANBUL_ZONE);

    private record CachedLatest(List<LiveFundCardResponse> responses, long timestamp) {
    }

    private record CachedFundDetail(FundEstimateDetailResponse response, long timestamp) {
    }

    private volatile CachedLatest cachedLatest = null;
    private final java.util.concurrent.atomic.AtomicLong cacheEpoch = new java.util.concurrent.atomic.AtomicLong(0);
    private final Map<String, CachedFundDetail> cachedDetails = new ConcurrentHashMap<>();

    private Clock effectiveClock() {
        return clock != null ? clock : Clock.system(ISTANBUL_ZONE);
    }

    @GetMapping({"", "/latest"})
    @Operation(summary = "Tüm Aktif Fonların Güncel Tahminleri")
    public ResponseEntity<List<LiveFundCardResponse>> getLatestEstimates(
            @RequestParam(required = false, defaultValue = "false") boolean force) {

        long now = effectiveClock().millis();
        CachedLatest snapshotCache = this.cachedLatest;
        if (!force && snapshotCache != null && (now - snapshotCache.timestamp() < CACHE_TTL_MS)) {
            return ResponseEntity.ok(snapshotCache.responses());
        }
        long startEpoch = cacheEpoch.get();

        List<Fund> activeFunds = fundRepository.findAllActiveFundsOrdered();
        Map<UUID, FundSnapshot> latestSnapshotByFundId = fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()
                .stream()
                .filter(s -> s.getFund() != null && s.getFund().getId() != null)
                .collect(Collectors.toMap(
                        s -> s.getFund().getId(),
                        Function.identity(),
                        (a, b) -> (a.getCreatedAt() != null && b.getCreatedAt() != null
                                && b.getCreatedAt().isAfter(a.getCreatedAt())) ? b : a));

        Map<UUID, EstimateRun> latestRunByFundId = force
                ? Collections.emptyMap()
                : estimateRunRepository.findLatestEstimateRunsForActiveFunds()
                        .stream()
                        .filter(r -> r.getFund() != null && r.getFund().getId() != null)
                        .collect(Collectors.toMap(
                                r -> r.getFund().getId(),
                                Function.identity(),
                                (a, b) -> a));

        List<LiveFundCardResponse> responses = new ArrayList<>(activeFunds.size());

        for (Fund fund : activeFunds) {
            FundSnapshot snap = latestSnapshotByFundId.get(fund.getId());
            LocalDate snapDate = snap != null ? snap.getSnapshotDate() : null;
            BigDecimal stockRatio = snap != null ? snap.getStockRatio() : null;
            BigDecimal tnv = snap != null ? snap.getTotalNetAssetValue() : null;

            if (force) {
                try {
                    FundEstimateDto estimate = returnCalculationService.calculateAndSave(fund.getCode());
                    responses.add(new LiveFundCardResponse(
                            fund.getId(), fund.getCode(), fund.getTitle(), fund.getManager(),
                            estimate.getCurrentPrice(), estimate.getEstimatedPrice(), estimate.getEstimatedReturn(),
                            estimate.getCoverageRatio(), estimate.getConfidenceLevel(), estimate.getCalculatedAt(),
                            snapDate, stockRatio, tnv));
                    continue;
                } catch (Exception e) {
                    log.warn("[EstimateController] Fon '{}' force hesaplama hatası: {}", fund.getCode(), e.getMessage());
                    continue;
                }
            }

            EstimateRun last = latestRunByFundId.get(fund.getId());
            boolean runMatchesSnap = last != null
                    && (snap == null || last.getSnapshot() == null || Objects.equals(last.getSnapshot().getId(), snap.getId()));
            if (runMatchesSnap) {
                BigDecimal curPrice = null;
                BigDecimal estPrice = null;
                try {
                    var tefasOpt = tefasClient.fetchLatestFundPrice(fund.getCode());
                    if (tefasOpt.isPresent() && tefasOpt.get().getUnitPrice() != null) {
                        curPrice = tefasOpt.get().getUnitPrice();
                        if (last.getEstimatedReturn() != null) {
                            estPrice = curPrice.multiply(BigDecimal.ONE.add(last.getEstimatedReturn()))
                                    .setScale(6, RoundingMode.HALF_UP);
                        }
                    }
                } catch (Exception ignored) {
                }

                responses.add(new LiveFundCardResponse(
                        fund.getId(), fund.getCode(), fund.getTitle(), fund.getManager(),
                        curPrice, estPrice, last.getEstimatedReturn(),
                        last.getCoverageRatio(), last.getConfidenceLevel(), last.getCalculatedAt(),
                        snapDate, stockRatio, tnv));
            } else {
                try {
                    FundEstimateDto estimate = returnCalculationService.calculateAndSave(fund.getCode());
                    responses.add(new LiveFundCardResponse(
                            fund.getId(), fund.getCode(), fund.getTitle(), fund.getManager(),
                            estimate.getCurrentPrice(), estimate.getEstimatedPrice(), estimate.getEstimatedReturn(),
                            estimate.getCoverageRatio(), estimate.getConfidenceLevel(), estimate.getCalculatedAt(),
                            snapDate, stockRatio, tnv));
                } catch (Exception ex) {
                    log.warn("[EstimateController] Fon '{}' ilk hesaplama yapılamadı: {}", fund.getCode(), ex.getMessage());
                }
            }
        }

        if (force) {
            cachedDetails.clear();
        }
        if (!responses.isEmpty() && cacheEpoch.get() == startEpoch) {
            this.cachedLatest = new CachedLatest(List.copyOf(responses), effectiveClock().millis());
        }

        return ResponseEntity.ok(responses);
    }

    @GetMapping("/{fundCode}")
    @Operation(summary = "Fonun Detaylı Tahmini ve Lider/Baskılayan Hisseleri")
    public ResponseEntity<FundEstimateDetailResponse> getEstimateForFund(
            @Parameter(description = "Resmi fon kodu", example = "TTE") @PathVariable String fundCode,
            @RequestParam(required = false, defaultValue = "false") boolean force) {

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);

        long now = effectiveClock().millis();
        CachedFundDetail cached = cachedDetails.get(normalizedCode);
        if (!force && cached != null && (now - cached.timestamp() < CACHE_TTL_MS)) {
            return ResponseEntity.ok(cached.response());
        }
        long startEpoch = cacheEpoch.get();

        Fund fund = fundRepository.findActiveByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Sistemde '" + normalizedCode + "' kodlu aktif bir fon bulunamadı!"));

        List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCode(normalizedCode, PageRequest.of(0, 1));
        FundSnapshot latestSnap = snapshots.isEmpty() ? null : snapshots.get(0);
        LocalDate snapshotDate = latestSnap != null ? latestSnap.getSnapshotDate() : null;
        BigDecimal stockRatio = latestSnap != null ? latestSnap.getStockRatio() : null;
        BigDecimal viopCashRatio = latestSnap != null ? latestSnap.getViopCashRatio() : null;
        BigDecimal totalNetAssetValue = latestSnap != null ? latestSnap.getTotalNetAssetValue() : null;

        if (!force) {
            List<EstimateRun> latestRuns = estimateRunRepository.findLatestByFundCode(normalizedCode, PageRequest.of(0, 1));
            if (!latestRuns.isEmpty()) {
                EstimateRun run = latestRuns.get(0);
                boolean runMatchesSnap = latestSnap == null
                        || run.getSnapshot() == null
                        || Objects.equals(run.getSnapshot().getId(), latestSnap.getId());
                List<EstimateDetail> details = runMatchesSnap
                        ? estimateDetailRepository.findByEstimateRunIdWithInstrument(run.getId())
                        : Collections.emptyList();

                if (!details.isEmpty()) {
                    BigDecimal estimatedReturn = run.getEstimatedReturn() != null ? run.getEstimatedReturn() : BigDecimal.ZERO;
                    BigDecimal curPrice = null;
                    BigDecimal estPrice = null;
                    try {
                        var tefasOpt = tefasClient.fetchLatestFundPrice(normalizedCode);
                        if (tefasOpt.isPresent() && tefasOpt.get().getUnitPrice() != null) {
                            curPrice = tefasOpt.get().getUnitPrice();
                            estPrice = curPrice.multiply(BigDecimal.ONE.add(estimatedReturn))
                                    .setScale(6, RoundingMode.HALF_UP);
                        }
                    } catch (Exception ignored) {
                    }

                    BigDecimal annualFee = fund.getAnnualFeeRatio() != null ? fund.getAnnualFeeRatio() : BigDecimal.ZERO;
                    BigDecimal dailyFee = annualFee.divide(BigDecimal.valueOf(365), 6, RoundingMode.HALF_UP);
                    BigDecimal grossReturn = estimatedReturn.add(dailyFee);

                    List<ContributorItem> allHoldings = details.stream()
                            .map(d -> new ContributorItem(
                                    d.getInstrument() != null ? d.getInstrument().getTicker() : "UNKNOWN",
                                    d.getInstrument() != null ? d.getInstrument().getTitle() : "Bilinmeyen Varlık",
                                    d.getEffectiveWeight(),
                                    d.getAssetReturn(),
                                    d.getWeightedContribution(),
                                    Boolean.TRUE.equals(d.getIsShort()),
                                    d.getInstrument() != null && d.getInstrument().getAssetClass() != null
                                            ? d.getInstrument().getAssetClass().name()
                                            : "EQUITY"))
                            .toList();

                    Comparator<ContributorItem> byContribution = Comparator.comparing(
                            item -> item.weightedContribution() != null ? item.weightedContribution() : BigDecimal.ZERO);

                    List<ContributorItem> leaders = allHoldings.stream()
                            .sorted(byContribution.reversed())
                            .limit(5)
                            .toList();

                    List<ContributorItem> laggards = allHoldings.stream()
                            .sorted(byContribution)
                            .limit(5)
                            .toList();

                    FundEstimateDetailResponse fastResponse = new FundEstimateDetailResponse(
                            run.getId(), normalizedCode, fund.getTitle(), fund.getManager(),
                            curPrice, estPrice, estimatedReturn, grossReturn, dailyFee,
                            run.getCoverageRatio(), run.getConfidenceLevel(), run.getCalculatedAt(),
                            snapshotDate, stockRatio, viopCashRatio, totalNetAssetValue,
                            leaders, laggards, allHoldings);

                    if (cacheEpoch.get() == startEpoch) {
                        cachedDetails.put(normalizedCode, new CachedFundDetail(fastResponse, effectiveClock().millis()));
                    }
                    return ResponseEntity.ok(fastResponse);
                }
            }
        }

        FundEstimateDto estimate = returnCalculationService.calculateAndSave(normalizedCode);

        List<FundEstimateDto.EstimateDetailItem> allItems = estimate.getDetails() != null
                ? new ArrayList<>(estimate.getDetails())
                : new ArrayList<>();

        Comparator<FundEstimateDto.EstimateDetailItem> byItemContribution = Comparator.comparing(
                item -> item.getWeightedContribution() != null ? item.getWeightedContribution() : BigDecimal.ZERO);

        allItems.sort(byItemContribution.reversed());

        List<ContributorItem> leaders = allItems.stream().limit(5).map(this::mapToContributor).toList();
        List<ContributorItem> laggards = allItems.stream().sorted(byItemContribution).limit(5).map(this::mapToContributor).toList();
        List<ContributorItem> allContributors = allItems.stream().map(this::mapToContributor).toList();

        FundEstimateDetailResponse response = new FundEstimateDetailResponse(
                estimate.getEstimateRunId(), estimate.getFundCode(), estimate.getFundTitle(), fund.getManager(),
                estimate.getCurrentPrice(), estimate.getEstimatedPrice(), estimate.getEstimatedReturn(),
                estimate.getGrossReturn(), estimate.getDailyFee(), estimate.getCoverageRatio(),
                estimate.getConfidenceLevel(), estimate.getCalculatedAt(),
                snapshotDate, stockRatio, viopCashRatio, totalNetAssetValue,
                leaders, laggards, allContributors);

        if (force) {
            this.cachedLatest = null;
        }
        if (cacheEpoch.get() == startEpoch) {
            cachedDetails.put(normalizedCode, new CachedFundDetail(response, effectiveClock().millis()));
        }
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{fundCode}/history")
    @Operation(summary = "Gün İçi Tahmin Geçmişi (Grafik Serisi)")
    public ResponseEntity<List<EstimateHistoryPoint>> getIntradayHistory(@PathVariable String fundCode) {
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        Fund fund = fundRepository.findActiveByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Aktif fon bulunamadı: " + normalizedCode));

        LocalDate today = LocalDate.now(effectiveClock());
        LocalDateTime startOfDay = today.atStartOfDay();
        LocalDateTime endOfDay = today.atTime(LocalTime.MAX);

        List<EstimateRun> history = estimateRunRepository.findEstimateHistory(fund.getId(), startOfDay, endOfDay);

        List<EstimateHistoryPoint> points = history.stream()
                .map(run -> new EstimateHistoryPoint(
                        run.getCalculatedAt(),
                        run.getEstimatedReturn(),
                        run.getCoverageRatio()))
                .toList();

        return ResponseEntity.ok(points);
    }

    private ContributorItem mapToContributor(FundEstimateDto.EstimateDetailItem item) {
        return new ContributorItem(
                item.getTicker(),
                item.getTitle(),
                item.getEffectiveWeight(),
                item.getAssetReturn(),
                item.getWeightedContribution(),
                item.isShort(),
                item.getAssetClass() != null ? item.getAssetClass() : "EQUITY");
    }

    public void invalidateCache() {
        this.cacheEpoch.incrementAndGet();
        this.cachedLatest = null;
        this.cachedDetails.clear();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPdfReportImported(PdfReportImportedEvent event) {
        invalidateCache();
        log.debug("[EstimateController] Yeni PDF ({}) sonrası tahmin önbelleği temizlendi.",
                event != null ? event.fundCode() : "?");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFundStateChanged(FundStateChangedEvent event) {
        invalidateCache();
        log.debug("[EstimateController] Fon ({}) durum değişikliği ({}) sonrası tahmin önbelleği temizlendi.",
                event != null ? event.fundCode() : "?",
                event != null ? event.action() : "?");
    }

    public record LiveFundCardResponse(
            UUID fundId,
            String fundCode,
            String fundTitle,
            String manager,
            BigDecimal officialPrice,
            BigDecimal estimatedPrice,
            BigDecimal estimatedReturn,
            BigDecimal coverageRatio,
            ConfidenceLevel confidenceLevel,
            LocalDateTime calculatedAt,
            LocalDate snapshotDate,
            BigDecimal stockRatio,
            BigDecimal totalNetAssetValue) {
    }

    public record FundEstimateDetailResponse(
            UUID estimateRunId,
            String fundCode,
            String fundTitle,
            String manager,
            BigDecimal currentPrice,
            BigDecimal estimatedPrice,
            BigDecimal estimatedReturn,
            BigDecimal grossReturn,
            BigDecimal dailyFee,
            BigDecimal coverageRatio,
            ConfidenceLevel confidenceLevel,
            LocalDateTime calculatedAt,
            LocalDate snapshotDate,
            BigDecimal stockRatio,
            BigDecimal viopCashRatio,
            BigDecimal totalNetAssetValue,
            List<ContributorItem> leaders,
            List<ContributorItem> laggards,
            List<ContributorItem> allHoldings) {
    }

    public record ContributorItem(
            String ticker,
            String title,
            BigDecimal effectiveWeight,
            BigDecimal assetReturn,
            BigDecimal weightedContribution,
            boolean isShort,
            String assetClass) {
    }

    public record EstimateHistoryPoint(
            LocalDateTime timestamp,
            BigDecimal estimatedReturn,
            BigDecimal coverageRatio) {
    }
}
