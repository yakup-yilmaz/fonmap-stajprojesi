package com.fonmap.infrastructure.service;

import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.entity.PriceQuote;
import com.fonmap.infrastructure.cache.PriceCacheService;
import com.fonmap.infrastructure.client.PriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.exception.PriceProviderException;
import com.fonmap.infrastructure.repository.InstrumentRepository;
import com.fonmap.infrastructure.repository.PriceQuoteRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PriceServiceTest {

    @Mock
    private PriceProvider yahooFinancePriceProvider;

    @Mock
    private PriceProvider bigparaPriceProvider;

    @Mock
    private PriceProvider tcmbPriceProvider;

    @Mock
    private PriceCacheService priceCacheService;

    @Mock
    private InstrumentRepository instrumentRepository;

    @Mock
    private PriceQuoteRepository priceQuoteRepository;

    private PriceService priceService;

    @BeforeEach
    void setUp() {
        priceService = new PriceService(
                yahooFinancePriceProvider,
                bigparaPriceProvider,
                tcmbPriceProvider,
                priceCacheService,
                instrumentRepository,
                priceQuoteRepository
        );

        lenient().when(priceCacheService.normalizeSymbol(anyString()))
                .thenAnswer(invocation -> {
                    String arg = invocation.getArgument(0);
                    return arg != null ? arg.trim().toUpperCase(java.util.Locale.ROOT) : "";
                });
    }

    @Test
    @DisplayName("1. Cache HIT: Fiyat Redis'te varsa dış sağlayıcılara ve DB'ye gidilmemeli")
    void shouldReturnPriceFromCacheWhenAvailable() {
        MarketPriceDto cachedDto = MarketPriceDto.of("THYAO", BigDecimal.valueOf(293.50), BigDecimal.valueOf(285.50), "CACHE");
        when(priceCacheService.getPrice("THYAO")).thenReturn(Optional.of(cachedDto));

        MarketPriceDto result = priceService.getPrice("THYAO");

        assertNotNull(result);
        assertEquals("THYAO", result.getSymbol());
        assertEquals(0, BigDecimal.valueOf(293.50).compareTo(result.getCurrentPrice()));
        verifyNoInteractions(yahooFinancePriceProvider, bigparaPriceProvider, tcmbPriceProvider, priceQuoteRepository);
    }

    @Test
    @DisplayName("2. Cache MISS: Yahoo'dan çekip istenen sembol anahtarıyla Redis'e ve DB'ye yazmalı")
    void shouldFetchFromYahooAndPersistWhenCacheMiss() {
        when(priceCacheService.getPrice("THYAO")).thenReturn(Optional.empty());
        MarketPriceDto liveDto = MarketPriceDto.of("THYAO", BigDecimal.valueOf(293.50), BigDecimal.valueOf(285.50), "YAHOO");
        when(yahooFinancePriceProvider.getPrice("THYAO")).thenReturn(liveDto);
        when(instrumentRepository.findByTicker("THYAO")).thenReturn(Optional.of(Instrument.builder().id(1L).ticker("THYAO").build()));

        MarketPriceDto result = priceService.getPrice("THYAO");

        assertNotNull(result);
        assertEquals(0, BigDecimal.valueOf(293.50).compareTo(result.getCurrentPrice()));
        verify(priceCacheService).putPrice(eq("THYAO"), eq(liveDto), eq(PriceCacheService.DEFAULT_PRICE_TTL));
        verify(priceQuoteRepository).save(any(PriceQuote.class));
    }

    @Test
    @DisplayName("3. Equity Failover: Yahoo çökerse yedek Bigpara devreye girmeli")
    void shouldFallbackToBigparaWhenYahooFails() {
        when(priceCacheService.getPrice("THYAO")).thenReturn(Optional.empty());
        when(yahooFinancePriceProvider.getPrice("THYAO"))
                .thenThrow(new PriceProviderException("YAHOO", "THYAO", "Yahoo timeout"));

        MarketPriceDto bigparaDto = MarketPriceDto.of("THYAO", BigDecimal.valueOf(293.50), BigDecimal.valueOf(285.50), "BIGPARA");
        when(bigparaPriceProvider.getPrice("THYAO")).thenReturn(bigparaDto);
        when(instrumentRepository.findByTicker("THYAO")).thenReturn(Optional.of(Instrument.builder().id(1L).ticker("THYAO").build()));

        MarketPriceDto result = priceService.getPrice("THYAO");

        assertNotNull(result);
        assertEquals("BIGPARA", result.getSource());
        verify(bigparaPriceProvider).getPrice("THYAO");
        verify(priceCacheService).putPrice(eq("THYAO"), eq(bigparaDto), eq(PriceCacheService.DEFAULT_PRICE_TTL));
        verify(priceQuoteRepository).save(any(PriceQuote.class));
    }

    @Test
    @DisplayName("4. Routing: Repo TCMB'ye (24h TTL), Döviz (USDTRY) birincil olarak Yahoo'ya yönlenmeli")
    void shouldRouteRepoToTcmbAndFxToYahooPrimary() {
        when(priceCacheService.getPrice("REPO")).thenReturn(Optional.empty());
        MarketPriceDto repoDto = MarketPriceDto.ofRepo("REPO", new BigDecimal("0.370000"), "TCMB");
        when(tcmbPriceProvider.getPrice("REPO")).thenReturn(repoDto);
        when(instrumentRepository.findByTicker("REPO")).thenReturn(Optional.of(Instrument.builder().id(2L).ticker("REPO").build()));

        MarketPriceDto repoRes = priceService.getPrice("REPO");
        assertEquals("TCMB", repoRes.getSource());
        verify(tcmbPriceProvider).getPrice("REPO");
        verify(priceCacheService).putPrice(eq("REPO"), eq(repoDto), eq(PriceCacheService.REPO_RATE_TTL));

        when(priceCacheService.getPrice("USDTRY")).thenReturn(Optional.empty());
        MarketPriceDto yahooFx = MarketPriceDto.of("USDTRY", new BigDecimal("49.10"), new BigDecimal("48.80"), "YAHOO_FINANCE");
        when(yahooFinancePriceProvider.getPrice("USDTRY")).thenReturn(yahooFx);
        when(instrumentRepository.findByTicker("USDTRY")).thenReturn(Optional.of(Instrument.builder().id(3L).ticker("USDTRY").build()));

        MarketPriceDto fxRes = priceService.getPrice("USDTRY");
        assertEquals("YAHOO_FINANCE", fxRes.getSource());
        assertTrue(fxRes.getDailyChangeRatio().compareTo(BigDecimal.ZERO) > 0, "Canlı Yahoo FX getirisi sıfırdan farklı olmalı");
        verify(yahooFinancePriceProvider).getPrice("USDTRY");
    }

    @Test
    @DisplayName("5. DB Fallback: Tüm sağlayıcılar çökerse DB'den dönmeli ama DB_FALLBACK tekrar Redis veya DB'ye yazılmamalı")
    void shouldFallbackToDatabaseWithoutCachingOrPersistingBack() {
        when(priceCacheService.getPrice("THYAO")).thenReturn(Optional.empty());
        when(yahooFinancePriceProvider.getPrice("THYAO"))
                .thenThrow(new PriceProviderException("YAHOO", "THYAO", "Yahoo kapalı"));
        when(bigparaPriceProvider.getPrice("THYAO"))
                .thenThrow(new PriceProviderException("BIGPARA", "THYAO", "Bigpara kapalı"));

        Instrument instrument = Instrument.builder().id(1L).ticker("THYAO").build();
        PriceQuote dbQuote = PriceQuote.builder()
                .instrument(instrument)
                .currentPrice(BigDecimal.valueOf(290.00))
                .previousClose(BigDecimal.valueOf(285.00))
                .dailyChangeRatio(BigDecimal.valueOf(0.017543))
                .quoteTime(LocalDateTime.now().minusHours(2))
                .source("YAHOO")
                .build();

        when(priceQuoteRepository.findLatestByTickerWithInstrument(eq("THYAO"), any(PageRequest.class)))
                .thenReturn(List.of(dbQuote));

        MarketPriceDto result = priceService.getPrice("THYAO");

        assertNotNull(result);
        assertEquals("DB_FALLBACK", result.getSource());
        assertEquals(0, BigDecimal.valueOf(290.00).compareTo(result.getCurrentPrice()));
        verify(priceCacheService, never()).putPrice(any());
        verify(priceCacheService, never()).putPrice(anyString(), any(), any());
        verify(priceQuoteRepository, never()).save(any());
    }

    @Test
    @DisplayName("6. FX Failover & Cache Key: Yahoo FX çökerse TCMB devreye girmeli ve istenen 'USDTRY' anahtarıyla önbelleklenmeli")
    void shouldFallbackToTcmbWhenYahooFailsForFxAndCacheUnderRequestedKey() {
        when(priceCacheService.getPrice("USDTRY")).thenReturn(Optional.empty());
        when(yahooFinancePriceProvider.getPrice("USDTRY"))
                .thenThrow(new PriceProviderException("YAHOO", "USDTRY", "Yahoo FX timeout"));

        MarketPriceDto tcmbUsdDto = MarketPriceDto.of("USD", BigDecimal.valueOf(48.85), BigDecimal.valueOf(48.85), "TCMB");
        when(tcmbPriceProvider.getPrice("USDTRY")).thenReturn(tcmbUsdDto);
        when(instrumentRepository.findByTicker("USDTRY")).thenReturn(Optional.of(Instrument.builder().id(3L).ticker("USDTRY").build()));

        MarketPriceDto result = priceService.getPrice("USDTRY");

        assertNotNull(result);
        assertEquals("TCMB_FX_FALLBACK", result.getSource());
        assertEquals("USDTRY", result.getSymbol());
        verify(priceCacheService).putPrice(eq("USDTRY"), any(MarketPriceDto.class), eq(PriceCacheService.DEFAULT_PRICE_TTL));
    }

    @Test
    @DisplayName("7. Batch getPrices: Eksik semboller varlık sınıfına göre gruplanıp toplu çekilmeli")
    void shouldBatchFetchMissingSymbolsByAssetClass() {
        when(priceCacheService.getPrices(anyList())).thenReturn(Map.of());
        when(yahooFinancePriceProvider.getPrices(List.of("THYAO", "ASELS"))).thenReturn(List.of(
                MarketPriceDto.of("THYAO", BigDecimal.valueOf(300), BigDecimal.valueOf(295), "YAHOO"),
                MarketPriceDto.of("ASELS", BigDecimal.valueOf(70), BigDecimal.valueOf(69), "YAHOO")
        ));
        when(yahooFinancePriceProvider.getPrices(List.of("USDTRY"))).thenReturn(List.of(
                MarketPriceDto.of("USDTRY", BigDecimal.valueOf(49), BigDecimal.valueOf(48.5), "YAHOO")
        ));
        when(tcmbPriceProvider.getPrices(List.of("REPO"))).thenReturn(List.of(
                MarketPriceDto.ofRepo("REPO", new BigDecimal("0.370000"), "TCMB")
        ));

        Map<String, MarketPriceDto> result = priceService.getPrices(List.of("THYAO", "ASELS", "USDTRY", "REPO"));

        assertEquals(4, result.size());
        verify(yahooFinancePriceProvider, times(1)).getPrices(List.of("THYAO", "ASELS"));
        verify(yahooFinancePriceProvider, times(1)).getPrices(List.of("USDTRY"));
        verify(tcmbPriceProvider, times(1)).getPrices(List.of("REPO"));
    }
}
