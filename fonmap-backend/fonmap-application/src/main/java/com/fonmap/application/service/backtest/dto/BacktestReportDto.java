package com.fonmap.application.service.backtest.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Bir fonun geçmiş iş günlerindeki seans sonu tahminlerini resmi TEFAS kapanışlarıyla
 * karşılaştıran ekonometrik backtest başarı karnesi DTO'su.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BacktestReportDto {

    private String fundCode;
    private String fundTitle;
    private LocalDate startDate;
    private LocalDate endDate;

    @Builder.Default
    private String status = "SUCCESS";

    private String message;

    @Builder.Default
    private Integer minDaysRequired = 30;

    @Builder.Default
    private Integer availableSnapshotCount = 0;

    private LocalDate earliestTestableDate;
    private LocalDate latestTestableDate;
    private List<String> snapshotTransitionLogs;

    /**
     * Portföy snapshot zincir bütünlüğü durumları.
     */
    public enum ChainIntegrityStatus {
        VALID,
        MISSING_LATEST_SNAPSHOT,
        INTERMEDIATE_GAP_DETECTED
    }

    @Builder.Default
    private ChainIntegrityStatus chainStatus = ChainIntegrityStatus.VALID;

    @Builder.Default
    private boolean requiresNewerSnapshot = false;

    private String integrityWarningMessage;
    private LocalDate safeSimulationEndDate;

    private RollingWindowSummary oneWeekSummary;
    private RollingWindowSummary oneMonthSummary;
    private RollingWindowSummary twoMonthsSummary;

    private Integer totalDaysTested;

    // Oran metrikleri ondalık ölçektedir (örn: 0.0015 = %0.15, 0.9500 = %95.00).
    private BigDecimal meanAbsoluteError;
    private BigDecimal rootMeanSquaredError;
    private BigDecimal maxError;
    private LocalDate maxErrorDate;
    private BigDecimal minError;
    private LocalDate minErrorDate;
    private BigDecimal directionalAccuracy;
    private BigDecimal successRate;
    private BigDecimal strictSuccessRate;

    private String fundCategory;
    private String ruleExplanation;
    private BigDecimal appliedNormalThreshold;
    private BigDecimal appliedStrictThreshold;

    private Integer perfectDaysCount;
    private Integer acceptableDaysCount;
    private Integer anomalyDaysCount;

    private List<DailyBacktestRecord> dailyRecords;

    /**
     * Tek bir işlem gününe ait point-in-time simülasyon ve sapma kaydı.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyBacktestRecord {

        private LocalDate date;
        private LocalDate snapshotDateUsed;
        private BigDecimal previousTefasPrice;
        private BigDecimal actualTefasPrice;
        private BigDecimal estimatedTefasPrice;
        private BigDecimal actualReturn;
        private BigDecimal estimatedReturn;
        private BigDecimal errorDiff;
        private BigDecimal absoluteError;
        private boolean directionMatched;
        private BigDecimal coverageRatio;
        private String toleranceStatus;
        private BigDecimal cumulativeEstimatedReturn;
        private BigDecimal cumulativeActualReturn;
        private boolean snapshotTransitionDay;
        private String transitionRemark;
    }

    /**
     * Kayan pencere (rolling window) özet hata ve başarı metrikleri.
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RollingWindowSummary {
        private String windowLabel;
        private Integer daysCount;
        private BigDecimal meanAbsoluteError;
        private BigDecimal rootMeanSquaredError;
        private BigDecimal directionalAccuracy;
        private BigDecimal successRate;
    }
}
