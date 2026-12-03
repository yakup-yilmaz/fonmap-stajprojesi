package com.fonmap.infrastructure.client;

import com.fonmap.infrastructure.client.dto.MarketPriceDto;

import java.util.List;

/**
 * Dış piyasa veri kaynaklarının (Yahoo Finance, Bigpara, TCMB) ortak anlık fiyat sözleşmesi.
 */
public interface PriceProvider {

    MarketPriceDto getPrice(String symbol);

    List<MarketPriceDto> getPrices(List<String> symbols);

    String getProviderName();
}
