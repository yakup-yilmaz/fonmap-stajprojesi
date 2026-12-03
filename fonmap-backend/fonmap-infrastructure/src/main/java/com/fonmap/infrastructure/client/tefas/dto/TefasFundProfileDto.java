package com.fonmap.infrastructure.client.tefas.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;

/**
 * TEFAS'tan otomatik keşfedilen fon unvanı, kurucu şirket, kategori ve güncel birim fiyat bilgileri.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
public class TefasFundProfileDto {

    private String fundCode;

    private String title;

    private String manager;

    private String category;

    private BigDecimal latestPrice;

    @Builder.Default
    private BigDecimal annualFeeRatio = new BigDecimal("0.0200");

    private boolean isFound;
}
