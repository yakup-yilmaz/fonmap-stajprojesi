package com.fonmap.application.service.calculation.dto;

import com.fonmap.domain.enums.ConfidenceLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Seans içi canlı fon getiri tahmini, tahmini birim fiyat ve varlık katkı kırılımı DTO'su.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FundEstimateDto implements Serializable {

    private static final long serialVersionUID = 1L;

    private UUID estimateRunId;
    private String fundCode;
    private String fundTitle;
    private BigDecimal currentPrice;
    private BigDecimal estimatedPrice;

    // Getiri, gider ve kapsama oranları ondalık ölçektedir (örn: 0.0150 = %1.50).
    private BigDecimal estimatedReturn;
    private BigDecimal grossReturn;
    private BigDecimal dailyFee;
    private BigDecimal coverageRatio;
    private ConfidenceLevel confidenceLevel;
    private boolean isOutlierClamped;
    private LocalDateTime calculatedAt;
    private List<EstimateDetailItem> details;

    /**
     * Tekil varlığın efektif ağırlık ve fon getirisine ağırlıklı katkı detayı.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EstimateDetailItem implements Serializable {
        private static final long serialVersionUID = 1L;

        private String ticker;
        private String title;
        private BigDecimal effectiveWeight;
        private BigDecimal assetReturn;
        private BigDecimal weightedContribution;
        private boolean isShort;
        private String assetClass;
    }
}
