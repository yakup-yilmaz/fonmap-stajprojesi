package com.fonmap.api.dto.admin;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Admin KAP PDF rapor yönetimi, önizleme ve geçmiş arşivi DTO modelleri.
 */
public final class AdminReportDtos {

    private AdminReportDtos() {
    }

    public record FetchUrlRequest(
            @NotBlank(message = "KAP PDF URL'si boş olamaz.")
            String url) {
    }

    public record UploadReportResponse(
            String snapshotId,
            String fundCode,
            LocalDate snapshotDate,
            BigDecimal totalNetAssetValue,
            BigDecimal stockRatio,
            BigDecimal viopCashRatio,
            Boolean isSuspicious,
            String message,
            Boolean alreadyImported) {
        public UploadReportResponse(
                String snapshotId,
                String fundCode,
                LocalDate snapshotDate,
                BigDecimal totalNetAssetValue,
                BigDecimal stockRatio,
                BigDecimal viopCashRatio,
                Boolean isSuspicious,
                String message) {
            this(snapshotId, fundCode, snapshotDate, totalNetAssetValue, stockRatio, viopCashRatio,
                    isSuspicious, message, false);
        }
    }

    public record FundReportItemDto(
            UUID snapshotId,
            UUID reportId,
            String fileName,
            LocalDate reportDate,
            LocalDateTime downloadedAt,
            String source,
            String sha256Hash,
            BigDecimal totalNetAssetValue,
            BigDecimal stockRatio,
            BigDecimal viopCashRatio,
            String status,
            boolean isActive) {
    }

    public record DiskReportFileDto(
            String fileName,
            long sizeInBytes,
            double sizeInKb,
            String modifiedDate,
            boolean isCurrentlyLoaded) {
    }

    public record FundReportHistoryResponse(
            String fundCode,
            String fundTitle,
            FundReportItemDto activeReport,
            List<FundReportItemDto> previousReports,
            List<DiskReportFileDto> availableDiskFiles) {
    }

    public record DeleteReportResponse(
            boolean success,
            String fundCode,
            String reportId,
            String message) {
    }
}
