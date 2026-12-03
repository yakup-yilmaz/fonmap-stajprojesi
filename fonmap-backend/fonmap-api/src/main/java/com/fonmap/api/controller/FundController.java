package com.fonmap.api.controller;

import com.fonmap.application.service.backtest.BacktestService;
import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundReport;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Vitrin fon kataloğu, fon künye detayı ve kamuya açık ekonometrik backtest uç noktaları.
 */
@RestController
@RequestMapping("/api/v1/funds")
@Slf4j
@Tag(name = "1. Fon Kataloğu (Fund Controller)", description = "Takip edilen aktif fonların kart listesi ve künye detayları")
@RequiredArgsConstructor
public class FundController {

    private final FundRepository fundRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final BacktestService backtestService;

    @GetMapping
    @Operation(summary = "Aktif Fonların Kart Listesi")
    public ResponseEntity<List<FundCardResponse>> getAllActiveFunds() {
        log.info("[FundController] GET /api/v1/funds isteği alındı.");

        List<Fund> funds = fundRepository.findAllActiveFundsOrdered();
        Map<UUID, FundSnapshot> latestByFundId = fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()
                .stream()
                .filter(s -> s.getFund() != null && s.getFund().getId() != null)
                .collect(Collectors.toMap(
                        s -> s.getFund().getId(),
                        Function.identity(),
                        (a, b) -> (a.getCreatedAt() != null && b.getCreatedAt() != null
                                && b.getCreatedAt().isAfter(a.getCreatedAt())) ? b : a));

        List<FundCardResponse> responseList = funds.stream()
                .map(fund -> toFundCardResponse(fund, latestByFundId.get(fund.getId())))
                .toList();

        return ResponseEntity.ok(responseList);
    }

    @GetMapping("/{code}")
    @Operation(summary = "Tek Bir Fonun Künye Detayı")
    public ResponseEntity<FundDetailResponse> getFundByCode(
            @Parameter(description = "Resmi fon kodu", example = "TTE") @PathVariable String code) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        Fund fund = fundRepository.findActiveByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Sistemde '" + normalizedCode + "' kodlu aktif bir fon bulunamadı!"));

        List<FundSnapshot> snapshots = fundSnapshotRepository.findLatestByFundCode(normalizedCode, PageRequest.of(0, 1));
        FundSnapshot latest = snapshots.isEmpty() ? null : snapshots.get(0);

        LocalDate snapshotDate = null;
        BigDecimal stockRatio = null;
        BigDecimal viopCashRatio = null;
        BigDecimal totalNetAssetValue = null;
        Boolean isSuspicious = false;
        LocalDate reportDate = null;
        LocalDateTime reportDownloadedAt = null;
        String reportSource = null;
        String reportSha256 = null;
        String reportStatus = null;

        if (latest != null) {
            snapshotDate = latest.getSnapshotDate();
            stockRatio = latest.getStockRatio();
            viopCashRatio = latest.getViopCashRatio();
            totalNetAssetValue = latest.getTotalNetAssetValue();
            isSuspicious = latest.getIsSuspicious();

            if (latest.getReport() != null) {
                FundReport report = latest.getReport();
                reportDate = report.getReportDate();
                reportDownloadedAt = report.getPublishDate() != null ? report.getPublishDate() : report.getCreatedAt();
                reportSource = report.getPdfUrl();
                reportSha256 = report.getPdfSha256();
                reportStatus = report.getStatus() != null ? report.getStatus().name() : "PARSED";
            } else {
                reportDate = latest.getSnapshotDate();
                reportDownloadedAt = latest.getCreatedAt();
                reportStatus = "PARSED";
            }
        }

        return ResponseEntity.ok(new FundDetailResponse(
                fund.getId(),
                fund.getCode(),
                fund.getTitle(),
                fund.getManager(),
                fund.getAnnualFeeRatio(),
                fund.getIsActive(),
                fund.getDisplayOrder(),
                snapshotDate,
                stockRatio,
                viopCashRatio,
                totalNetAssetValue,
                isSuspicious,
                reportDate,
                reportDownloadedAt,
                reportSource,
                reportSha256,
                reportStatus));
    }

    @GetMapping("/{code}/backtest")
    @Operation(summary = "Fonun Ekonometrik Backtest Raporunu Getir")
    public ResponseEntity<BacktestReportDto> getFundBacktest(
            @PathVariable String code,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {

        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Başlangıç tarihi bitiş tarihinden sonra olamaz!");
        }
        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        fundRepository.findActiveByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Sistemde '" + normalizedCode + "' kodlu aktif bir fon bulunamadı!"));

        return ResponseEntity.ok(backtestService.getOrRunBacktest(normalizedCode, startDate, endDate, false));
    }

    private FundCardResponse toFundCardResponse(Fund fund, FundSnapshot latest) {
        LocalDate snapshotDate = null;
        BigDecimal stockRatio = null;
        BigDecimal totalNetAssetValue = null;
        LocalDate reportDate = null;
        LocalDateTime reportDownloadedAt = null;
        String reportSource = null;
        String reportSha256 = null;
        String reportStatus = null;

        if (latest != null) {
            snapshotDate = latest.getSnapshotDate();
            stockRatio = latest.getStockRatio();
            totalNetAssetValue = latest.getTotalNetAssetValue();

            if (latest.getReport() != null) {
                FundReport report = latest.getReport();
                reportDate = report.getReportDate();
                reportDownloadedAt = report.getPublishDate() != null ? report.getPublishDate() : report.getCreatedAt();
                reportSource = report.getPdfUrl();
                reportSha256 = report.getPdfSha256();
                reportStatus = report.getStatus() != null ? report.getStatus().name() : "PARSED";
            } else {
                reportDate = latest.getSnapshotDate();
                reportDownloadedAt = latest.getCreatedAt();
                reportStatus = "PARSED";
            }
        }

        return new FundCardResponse(
                fund.getId(),
                fund.getCode(),
                fund.getTitle(),
                fund.getManager(),
                fund.getAnnualFeeRatio(),
                fund.getDisplayOrder(),
                snapshotDate,
                stockRatio,
                totalNetAssetValue,
                reportDate,
                reportDownloadedAt,
                reportSource,
                reportSha256,
                reportStatus);
    }

    public record FundCardResponse(
            UUID id,
            String code,
            String title,
            String manager,
            BigDecimal annualFeeRatio,
            Integer displayOrder,
            LocalDate latestSnapshotDate,
            BigDecimal latestStockRatio,
            BigDecimal latestTotalNetAssetValue,
            LocalDate reportDate,
            LocalDateTime reportDownloadedAt,
            String reportSource,
            String reportSha256,
            String reportStatus) {
    }

    public record FundDetailResponse(
            UUID id,
            String code,
            String title,
            String manager,
            BigDecimal annualFeeRatio,
            Boolean isActive,
            Integer displayOrder,
            LocalDate latestSnapshotDate,
            BigDecimal stockRatio,
            BigDecimal viopCashRatio,
            BigDecimal totalNetAssetValue,
            Boolean isSnapshotSuspicious,
            LocalDate reportDate,
            LocalDateTime reportDownloadedAt,
            String reportSource,
            String reportSha256,
            String reportStatus) {
    }
}
