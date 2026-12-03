package com.fonmap.infrastructure.parser.dto;

import com.fonmap.domain.enums.AssetClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * KAP portföy dağılım PDF'inden ayrıştırılan üst özet bilgileri (TNV, rapor tarihi, oranlar)
 * ve pozisyon satırlarını tek pakette taşıyan rapor DTO'su.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ParsedPortfolioReportDto implements Serializable {

    private static final long serialVersionUID = 1L;

    private String fundCode;

    private LocalDate reportDate;

    private BigDecimal totalNetAssetValue;

    private BigDecimal stockRatio;

    private BigDecimal viopCashRatio;

    private BigDecimal unitSharePrice;

    private BigDecimal totalShareCount;

    private String parserStrategyName;

    @Builder.Default
    private List<ParsedHoldingDto> holdings = new ArrayList<>();

    public int getItemCount() {
        return holdings != null ? holdings.size() : 0;
    }

    public BigDecimal calculateTotalWeight() {
        if (holdings == null || holdings.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal sum = BigDecimal.ZERO;
        for (ParsedHoldingDto h : holdings) {
            if (h.getWeightRatio() != null) {
                sum = sum.add(h.getWeightRatio());
            }
        }
        return sum.setScale(6, RoundingMode.HALF_UP);
    }

    public BigDecimal calculateEquityWeightSum() {
        if (holdings == null || holdings.isEmpty()) {
            return BigDecimal.ZERO;
        }

        BigDecimal sum = BigDecimal.ZERO;
        for (ParsedHoldingDto h : holdings) {
            if (h.isEquity() && h.getWeightRatio() != null) {
                sum = sum.add(h.getWeightRatio());
            }
        }
        return sum.setScale(6, RoundingMode.HALF_UP);
    }

    public boolean isConsistent() {
        if (holdings == null || holdings.isEmpty()) {
            return false;
        }
        BigDecimal totalWeight = calculateTotalWeight();
        return totalWeight.compareTo(BigDecimal.ZERO) > 0;
    }
}
