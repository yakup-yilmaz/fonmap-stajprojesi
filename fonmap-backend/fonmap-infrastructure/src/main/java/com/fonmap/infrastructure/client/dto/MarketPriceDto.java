package com.fonmap.infrastructure.client.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Dış fiyat sağlayıcılarından dönen piyasa verilerinin ortak taşıma nesnesi.
 * Günlük getiri oranı her zaman {@code (currentPrice / previousClose) - 1} formülüyle 6 basamak hassasiyetle hesaplanır.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketPriceDto implements Serializable {

    private static final long serialVersionUID = 1L;
    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private String symbol;

    private BigDecimal currentPrice;

    private BigDecimal previousClose;

    private BigDecimal dailyChangeRatio;

    private String source;

    @Builder.Default
    private LocalDateTime quoteTime = LocalDateTime.now(ISTANBUL_ZONE);

    public static MarketPriceDto of(String symbol, BigDecimal currentPrice, BigDecimal previousClose, String source) {
        BigDecimal changeRatio = BigDecimal.ZERO;
        if (currentPrice != null && previousClose != null && previousClose.compareTo(BigDecimal.ZERO) > 0) {
            changeRatio = currentPrice
                    .divide(previousClose, 6, RoundingMode.HALF_UP)
                    .subtract(BigDecimal.ONE);
        }

        return MarketPriceDto.builder()
                .symbol(symbol)
                .currentPrice(currentPrice)
                .previousClose(previousClose)
                .dailyChangeRatio(changeRatio)
                .source(source)
                .quoteTime(LocalDateTime.now(ISTANBUL_ZONE))
                .build();
    }

    // Repo/mevduat için günlük faiz tahakkuku: annualRate / 365
    public static MarketPriceDto ofRepo(String symbol, BigDecimal annualRate, String source) {
        BigDecimal dailyAccrual = BigDecimal.ZERO;
        if (annualRate != null && annualRate.compareTo(BigDecimal.ZERO) > 0) {
            dailyAccrual = annualRate.divide(BigDecimal.valueOf(365), 6, RoundingMode.HALF_UP);
        }

        return MarketPriceDto.builder()
                .symbol(symbol)
                .currentPrice(annualRate)
                .previousClose(annualRate)
                .dailyChangeRatio(dailyAccrual)
                .source(source)
                .quoteTime(LocalDateTime.now(ISTANBUL_ZONE))
                .build();
    }
}
