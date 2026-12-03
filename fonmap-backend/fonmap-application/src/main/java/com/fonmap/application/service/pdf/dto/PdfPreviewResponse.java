package com.fonmap.application.service.pdf.dto;

import com.fonmap.domain.enums.AssetClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Portföy PDF dosyalarının veritabanına yazılmadan önceki ayrıştırma ve doğrulama önizleme DTO'su.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PdfPreviewResponse implements Serializable {

    private static final long serialVersionUID = 1L;

    private String fundCode;
    private String fundTitle;
    private LocalDate reportDate;
    private BigDecimal totalNetAssetValue;
    private String detectedParserStrategy;
    private int totalItemsCount;

    // Ağırlık ve beyan oranları yüzde cinsindendir (örn: 99.85 = %99.85).
    private BigDecimal totalPortfolioWeight;
    private BigDecimal stockRatioDeclared;
    private BigDecimal viopCashRatioDeclared;
    private boolean sanityCheckPassed;
    private String sanityCheckMessage;
    private AssetBreakdownDto assetBreakdown;
    private List<HoldingPreviewItemDto> holdings;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AssetBreakdownDto implements Serializable {
        private static final long serialVersionUID = 1L;

        private CategorySummary equity;
        private CategorySummary viop;
        private CategorySummary depositAndRepo;
        private CategorySummary bond;
        private CategorySummary other;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CategorySummary implements Serializable {
        private static final long serialVersionUID = 1L;

        private int count;
        private BigDecimal weightPercentage;
        private String description;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HoldingPreviewItemDto implements Serializable {
        private static final long serialVersionUID = 1L;

        private String ticker;
        private String securityName;
        private String isinCode;
        private AssetClass assetClass;
        private BigDecimal weightPercentage;
        private BigDecimal nominalAmount;
        private BigDecimal reportPrice;
        private BigDecimal totalValue;
        private Boolean isShort;
    }
}
