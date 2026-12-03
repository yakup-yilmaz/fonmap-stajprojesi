package com.fonmap.application.service.reconciliation.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Gün sonu seans tahmini ile resmi TEFAS getirisi arasındaki mutabakat sonucunu taşıyan DTO.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReconciliationDto implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String fundCode;
    private String fundTitle;
    private LocalDate date;

    // Getiri ve hata değerleri ondalık orandır (errorDiff = predictedReturn - actualReturn).
    private BigDecimal predictedReturn;
    private BigDecimal actualReturn;
    private BigDecimal errorDiff;
    private BigDecimal absoluteError;
    private boolean isVerified;
    private LocalDateTime verifiedAt;

    /**
     * Fonun doğrulanmış mutabakat kayıtlarına göre MAE, RMSE ve yön doğruluğu özeti.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PerformanceMetrics implements Serializable {
        private static final long serialVersionUID = 1L;

        private String fundCode;
        private int totalDays;
        private BigDecimal mae;
        private BigDecimal rmse;
        private BigDecimal directionalAccuracy;
    }
}
