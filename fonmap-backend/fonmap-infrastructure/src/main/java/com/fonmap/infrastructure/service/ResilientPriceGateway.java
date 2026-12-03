package com.fonmap.infrastructure.service;

import com.fonmap.infrastructure.client.PriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Yahoo Finance, Bigpara ve TCMB fiyat sağlayıcı çağrılarını Resilience4j {@code @Retry} ve
 * {@code @CircuitBreaker} koruması altında sarmalayan ağ geçidi.
 */
@Component
public class ResilientPriceGateway {

    private final PriceProvider yahooFinancePriceProvider;
    private final PriceProvider bigparaPriceProvider;
    private final PriceProvider tcmbPriceProvider;

    public ResilientPriceGateway(
            @Qualifier("yahooFinancePriceProvider") PriceProvider yahooFinancePriceProvider,
            @Qualifier("bigparaPriceProvider") PriceProvider bigparaPriceProvider,
            @Qualifier("tcmbPriceProvider") PriceProvider tcmbPriceProvider) {
        this.yahooFinancePriceProvider = yahooFinancePriceProvider;
        this.bigparaPriceProvider = bigparaPriceProvider;
        this.tcmbPriceProvider = tcmbPriceProvider;
    }

    @Retry(name = "yahoo")
    @CircuitBreaker(name = "yahoo")
    public MarketPriceDto fetchFromYahoo(String symbol) {
        return yahooFinancePriceProvider.getPrice(symbol);
    }

    @Retry(name = "bigpara")
    @CircuitBreaker(name = "bigpara")
    public MarketPriceDto fetchFromBigpara(String symbol) {
        return bigparaPriceProvider.getPrice(symbol);
    }

    @Retry(name = "tcmb")
    @CircuitBreaker(name = "tcmb")
    public MarketPriceDto fetchFromTcmb(String symbol) {
        return tcmbPriceProvider.getPrice(symbol);
    }

    @CircuitBreaker(name = "yahoo")
    public List<MarketPriceDto> fetchBatchFromYahoo(List<String> symbols) {
        return yahooFinancePriceProvider.getPrices(symbols);
    }

    @CircuitBreaker(name = "bigpara")
    public List<MarketPriceDto> fetchBatchFromBigpara(List<String> symbols) {
        return bigparaPriceProvider.getPrices(symbols);
    }

    @CircuitBreaker(name = "tcmb")
    public List<MarketPriceDto> fetchBatchFromTcmb(List<String> symbols) {
        return tcmbPriceProvider.getPrices(symbols);
    }
}
