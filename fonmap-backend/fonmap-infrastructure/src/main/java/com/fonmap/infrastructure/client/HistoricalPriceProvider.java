package com.fonmap.infrastructure.client;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Backtest ve ağırlık kalibrasyonu için tarihsel günlük kapanış fiyat serisi sağlayan arayüz.
 */
public interface HistoricalPriceProvider {

    Map<LocalDate, BigDecimal> getHistoricalCloses(String symbol, LocalDate startDate, LocalDate endDate);

    Map<String, Map<LocalDate, BigDecimal>> getHistoricalClosesBatch(List<String> symbols, LocalDate startDate, LocalDate endDate);

    String getProviderName();
}
