package com.fonmap.api.dto.admin;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Admin fon yönetimi (ekleme, güncelleme, listeleme, silme/geri yükleme) DTO modelleri.
 */
public final class AdminFundDtos {

    private AdminFundDtos() {
    }

    public record CreateFundRequest(
            @NotBlank(message = "Fon kodu boş olamaz.")
            @Size(min = 2, max = 10, message = "Fon kodu 2 ile 10 karakter arasında olmalıdır.")
            @Pattern(regexp = "^\\s*[A-Za-z0-9]{2,10}\\s*$", message = "Fon kodu yalnızca 2-10 harf ve rakam içerebilir.")
            String code,
            @Size(max = 255, message = "Fon unvanı en fazla 255 karakter olabilir.")
            String title,
            @Size(max = 255, message = "Yönetici adı en fazla 255 karakter olabilir.")
            String manager,
            @DecimalMin(value = "0.0", message = "annualFeeRatio negatif olamaz.")
            @DecimalMax(value = "1.0", message = "annualFeeRatio 0 ile 1 arasında bir oran olmalıdır.")
            BigDecimal annualFeeRatio,
            Integer displayOrder,
            Boolean autoDiscover) {
    }

    public record UpdateFundRequest(
            @Size(max = 255, message = "Fon unvanı en fazla 255 karakter olabilir.")
            String title,
            @Size(max = 255, message = "Yönetici adı en fazla 255 karakter olabilir.")
            String manager,
            @DecimalMin(value = "0.0", message = "annualFeeRatio negatif olamaz.")
            @DecimalMax(value = "1.0", message = "annualFeeRatio 0 ile 1 arasında bir oran olmalıdır.")
            BigDecimal annualFeeRatio,
            Boolean isActive,
            Integer displayOrder) {
    }

    public record CreateFundResponse(
            UUID id,
            String code,
            String title,
            String manager,
            BigDecimal annualFeeRatio,
            Boolean isActive,
            Integer displayOrder,
            Boolean reportDiscovered,
            String message,
            LocalDate reportDate,
            BigDecimal stockRatio,
            BigDecimal totalNetAssetValue) {
    }

    public record FundLookupResponse(
            String fundCode,
            String title,
            String manager,
            String category,
            BigDecimal latestPrice,
            BigDecimal defaultFeeRatio,
            Boolean found) {
    }

    public record AdminFundResponse(
            UUID id,
            String code,
            String title,
            String manager,
            BigDecimal annualFeeRatio,
            Boolean isActive,
            Integer displayOrder,
            LocalDateTime deletedAt,
            String deletedBy,
            LocalDate latestSnapshotDate,
            BigDecimal latestStockRatio,
            BigDecimal latestTotalNetAssetValue,
            LocalDate reportDate,
            LocalDateTime reportDownloadedAt,
            String reportSource,
            String reportSha256,
            String reportStatus) {
    }

    public record DeleteFundResponse(
            boolean success,
            String fundCode,
            String mode,
            LocalDateTime deletedAt,
            String message) {
    }

    public record RestoreFundResponse(
            boolean success,
            String fundCode,
            String message) {
    }
}
