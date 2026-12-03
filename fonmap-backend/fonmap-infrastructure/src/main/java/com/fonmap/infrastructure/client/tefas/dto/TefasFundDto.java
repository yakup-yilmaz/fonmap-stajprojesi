package com.fonmap.infrastructure.client.tefas.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * TEFAS resmi API'sinden çekilen günlük fon birim pay fiyatı, büyüklük ve net getiri taşıma nesnesi.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
public class TefasFundDto {

    private String fundCode;

    private LocalDate priceDate;

    private BigDecimal unitPrice;

    private BigDecimal outstandingShares;

    private BigDecimal totalPortfolioValue;

    private BigDecimal dailyReturn;

    private LocalDateTime fetchedAt;
}
