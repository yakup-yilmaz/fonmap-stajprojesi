package com.fonmap.infrastructure.parser.dto;

import com.fonmap.domain.enums.AssetClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * KAP portföy dağılım PDF tablosundan ayrıştırılan tekil menkul kıymet/pozisyon satırı.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ParsedHoldingDto implements Serializable {

    private static final long serialVersionUID = 1L;

    private String ticker;

    private String securityName;

    private String isinCode;

    private BigDecimal nominalAmount;

    private BigDecimal unitCost;

    private BigDecimal reportPrice;

    private BigDecimal totalValue;

    private BigDecimal weightRatio;

    @Builder.Default
    private Boolean isShort = false;

    private AssetClass assetClassHint;

    private LocalDate maturityDate;

    private BigDecimal interestRate;

    public boolean isEquity() {
        return AssetClass.EQUITY.equals(this.assetClassHint);
    }

    public boolean isViop() {
        return AssetClass.VIOP.equals(this.assetClassHint);
    }

    public boolean isDepositOrRepo() {
        return AssetClass.DEPOSIT.equals(this.assetClassHint);
    }

    public boolean isBondOrSukuk() {
        return AssetClass.BOND.equals(this.assetClassHint);
    }

    public BigDecimal getAbsoluteWeight() {
        return weightRatio != null ? weightRatio.abs() : BigDecimal.ZERO;
    }
}
