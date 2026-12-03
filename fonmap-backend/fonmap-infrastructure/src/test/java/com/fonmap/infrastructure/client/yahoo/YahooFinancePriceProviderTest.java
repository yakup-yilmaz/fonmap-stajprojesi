package com.fonmap.infrastructure.client.yahoo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.exception.PriceProviderException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class YahooFinancePriceProviderTest {

    private YahooFinancePriceProvider priceProvider;

    @BeforeEach
    void setUp() {
        priceProvider = new YahooFinancePriceProvider(new ObjectMapper());
    }

    @Test
    @Tag("integration")
    @DisplayName("Yahoo Finance canlı API'sinden THYAO fiyatı başarıyla çekilmeli")
    void shouldFetchLiveThyaoPrice() {
        MarketPriceDto dto = priceProvider.getPrice("THYAO");

        assertNotNull(dto, "DTO boş olmamalı");
        assertEquals("THYAO", dto.getSymbol());
        assertEquals("YAHOO_FINANCE", dto.getSource());
        assertNotNull(dto.getCurrentPrice(), "Anlık fiyat dolu olmalı");
        assertNotNull(dto.getPreviousClose(), "Dünkü kapanış dolu olmalı");
        assertNotNull(dto.getDailyChangeRatio(), "Getiri yüzdesi hesaplanmış olmalı");

        assertTrue(dto.getCurrentPrice().compareTo(BigDecimal.ZERO) > 0, "Fiyat sıfırdan büyük olmalı");
        assertTrue(dto.getPreviousClose().compareTo(BigDecimal.ZERO) > 0, "Kapanış sıfırdan büyük olmalı");

        System.out.printf(">>> Test Başarılı: %s | Anlık: %s TL | Dünkü: %s TL | Getiri: %%%s%n",
                dto.getSymbol(), dto.getCurrentPrice(), dto.getPreviousClose(),
                dto.getDailyChangeRatio().multiply(BigDecimal.valueOf(100)));
    }

    @Test
    @Tag("integration")
    @DisplayName("Yahoo Finance canlı API'sinden Dolar (USDTRY) kuru başarıyla çekilmeli")
    void shouldFetchLiveUsdTryRate() {
        MarketPriceDto dto = priceProvider.getPrice("USDTRY");

        assertNotNull(dto);
        assertEquals("USDTRY", dto.getSymbol());
        assertTrue(dto.getCurrentPrice().compareTo(BigDecimal.valueOf(20)) > 0, "Dolar kuru 20'den büyük olmalı");

        System.out.printf(">>> Dolar Testi Başarılı: %s | Kur: %s TL%n", dto.getSymbol(), dto.getCurrentPrice());
    }

    @Test
    @Tag("integration")
    @DisplayName("Toplu fiyat çekme (getPrices) birden fazla hisseyi eşzamanlı getirmeli")
    void shouldFetchMultiplePricesConcurrently() {
        List<String> symbols = List.of("THYAO", "ASELS", "BIMAS");
        List<MarketPriceDto> prices = priceProvider.getPrices(symbols);

        assertNotNull(prices);
        assertFalse(prices.isEmpty(), "Fiyat listesi boş olmamalı");
        assertEquals(3, prices.size(), "3 hissenin de fiyatı gelmeli");

        for (MarketPriceDto dto : prices) {
            System.out.printf(">>> Toplu Çekim: %s = %s TL%n", dto.getSymbol(), dto.getCurrentPrice());
        }
    }

    @Test
    @DisplayName("Seans kapalı veya işlem yokken regularMarketPrice sıfır gelirse previousClose baz alınmalı")
    void shouldFallbackToPreviousCloseWhenRegularMarketPriceIsZero() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://query1.finance.yahoo.com/v8/finance/chart");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        YahooFinancePriceProvider provider = new YahooFinancePriceProvider(new ObjectMapper(), builder.build());

        String mockJson = """
            {
              "chart": {
                "result": [
                  {
                    "meta": {
                      "currency": "TRY",
                      "symbol": "DESA.IS",
                      "regularMarketPrice": 0.0,
                      "previousClose": 85.50,
                      "chartPreviousClose": 85.50
                    }
                  }
                ],
                "error": null
              }
            }
            """;

        mockServer.expect(requestTo("https://query1.finance.yahoo.com/v8/finance/chart/DESA.IS"))
                .andRespond(withSuccess(mockJson, MediaType.APPLICATION_JSON));

        MarketPriceDto dto = provider.getPrice("DESA");

        assertNotNull(dto);
        assertEquals("DESA", dto.getSymbol());
        assertEquals(0, BigDecimal.valueOf(85.50).compareTo(dto.getCurrentPrice()));
        assertEquals(0, BigDecimal.valueOf(85.50).compareTo(dto.getPreviousClose()));
        assertEquals(0, BigDecimal.ZERO.compareTo(dto.getDailyChangeRatio()), "Gün içi değişim %0 olmalı");
        mockServer.verify();
    }

    @Test
    @DisplayName("Hem regularMarketPrice hem previousClose sıfırsa PriceProviderException fırlatılmalı")
    void shouldThrowExceptionWhenBothPricesAreZero() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://query1.finance.yahoo.com/v8/finance/chart");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        YahooFinancePriceProvider provider = new YahooFinancePriceProvider(new ObjectMapper(), builder.build());

        String mockJson = """
            {
              "chart": {
                "result": [
                  {
                    "meta": {
                      "currency": "TRY",
                      "symbol": "DESA.IS",
                      "regularMarketPrice": 0.0,
                      "previousClose": 0.0
                    }
                  }
                ],
                "error": null
              }
            }
            """;

        mockServer.expect(requestTo("https://query1.finance.yahoo.com/v8/finance/chart/DESA.IS"))
                .andRespond(withSuccess(mockJson, MediaType.APPLICATION_JSON));

        assertThrows(PriceProviderException.class, () -> provider.getPrice("DESA"));
        mockServer.verify();
    }
}
