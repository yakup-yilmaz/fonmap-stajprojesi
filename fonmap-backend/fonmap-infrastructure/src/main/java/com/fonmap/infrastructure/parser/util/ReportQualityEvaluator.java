package com.fonmap.infrastructure.parser.util;

import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/**
 * Ayrıştırılmış portföy dağılım raporunun tamlık ve finansal tutarlılık puanını değerlendiren yardımcı sınıf.
 */
public final class ReportQualityEvaluator {

    private static final BigDecimal MIN_STRICT_WEIGHT = new BigDecimal("0.80");
    private static final BigDecimal MAX_STRICT_SPOT_WEIGHT = new BigDecimal("1.25");
    private static final BigDecimal MAX_STRICT_VIOP_WEIGHT = new BigDecimal("1.60");
    private static final BigDecimal MIN_RELAXED_WEIGHT = new BigDecimal("0.55");
    private static final BigDecimal MAX_RELAXED_WEIGHT = new BigDecimal("2.00");
    private static final BigDecimal CONCENTRATED_FUND_WEIGHT = new BigDecimal("0.85");

    private ReportQualityEvaluator() {
    }

    public static BigDecimal calculateGrossWeight(ParsedPortfolioReportDto report) {
        if (report == null || report.getHoldings() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (ParsedHoldingDto h : report.getHoldings()) {
            if (h.getWeightRatio() != null) {
                sum = sum.add(h.getWeightRatio().abs());
            }
        }
        return sum.setScale(6, RoundingMode.HALF_UP);
    }

    public static boolean hasViopPositions(ParsedPortfolioReportDto report) {
        if (report == null) {
            return false;
        }
        if (report.getViopCashRatio() != null && report.getViopCashRatio().compareTo(BigDecimal.ZERO) > 0) {
            return true;
        }
        if (report.getHoldings() == null) {
            return false;
        }
        for (ParsedHoldingDto h : report.getHoldings()) {
            if (h.getAssetClassHint() == AssetClass.VIOP
                    || (h.getTicker() != null && h.getTicker().toUpperCase(Locale.ROOT).startsWith("F_"))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasMinimumHoldings(ParsedPortfolioReportDto report) {
        if (report == null || report.getHoldings() == null || report.getHoldings().isEmpty()) {
            return false;
        }
        int count = report.getHoldings().size();
        BigDecimal grossWeight = calculateGrossWeight(report);
        return count >= 3 || grossWeight.compareTo(CONCENTRATED_FUND_WEIGHT) >= 0;
    }

    public static boolean isStrictValid(ParsedPortfolioReportDto report) {
        if (report == null || report.getReportDate() == null || !hasMinimumHoldings(report)) {
            return false;
        }
        BigDecimal grossWeight = calculateGrossWeight(report);
        BigDecimal maxAllowed = hasViopPositions(report) ? MAX_STRICT_VIOP_WEIGHT : MAX_STRICT_SPOT_WEIGHT;
        return grossWeight.compareTo(MIN_STRICT_WEIGHT) >= 0 && grossWeight.compareTo(maxAllowed) <= 0;
    }

    public static boolean isRelaxedValid(ParsedPortfolioReportDto report) {
        if (report == null || !hasMinimumHoldings(report)) {
            return false;
        }
        BigDecimal grossWeight = calculateGrossWeight(report);
        return grossWeight.compareTo(MIN_RELAXED_WEIGHT) >= 0 && grossWeight.compareTo(MAX_RELAXED_WEIGHT) <= 0;
    }

    public static int qualityScore(ParsedPortfolioReportDto report) {
        if (report == null || report.getHoldings() == null || report.getHoldings().isEmpty()) {
            return 0;
        }
        int score = 0;
        if (report.getReportDate() != null) {
            score += 40;
        }
        if (report.getTotalNetAssetValue() != null && report.getTotalNetAssetValue().compareTo(BigDecimal.ZERO) > 0) {
            score += 20;
        }

        BigDecimal grossWeight = calculateGrossWeight(report);
        BigDecimal distance = grossWeight.subtract(BigDecimal.ONE).abs();
        int weightScore = Math.max(0, 40 - distance.multiply(BigDecimal.valueOf(100)).intValue());
        score += weightScore;

        if (report.getTotalNetAssetValue() != null && report.getTotalNetAssetValue().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal sumValue = report.getHoldings().stream()
                    .filter(h -> h.getTotalValue() != null)
                    .map(h -> h.getTotalValue().abs())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal ratio = sumValue.divide(report.getTotalNetAssetValue(), 4, RoundingMode.HALF_UP);
            if (ratio.compareTo(MIN_STRICT_WEIGHT) >= 0 && ratio.compareTo(MAX_STRICT_SPOT_WEIGHT) <= 0) {
                score += 15;
            }
        }
        return score;
    }

    public static boolean isSuspicious(ParsedPortfolioReportDto report) {
        if (report == null || report.getReportDate() == null) {
            return true;
        }
        if (report.getTotalNetAssetValue() == null || report.getTotalNetAssetValue().compareTo(BigDecimal.ZERO) <= 0) {
            return true;
        }
        return !isStrictValid(report);
    }
}
