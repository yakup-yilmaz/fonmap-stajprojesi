package com.fonmap.application.service.drift.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Tek bir portföy pozisyonunun rapor tarihinden seans açılışına kadar hesaplanan
 * fiyat büyüme çarpanını ve normalize edilmiş güncel ağırlığını taşıyan DTO.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DriftedHoldingDto implements Serializable {

    private static final long serialVersionUID = 1L;

    private UUID holdingId;
    private String ticker;
    private String isinCode;

    // Ağırlıklar ondalık orandır (örn: 0.1500 = %15.00); growthFactor = P(t-1) / P(t0).
    private BigDecimal initialWeight;
    private BigDecimal reportPrice;
    private BigDecimal previousClose;
    private BigDecimal growthFactor;
    private BigDecimal effectiveWeight;
    private boolean isShort;
}
