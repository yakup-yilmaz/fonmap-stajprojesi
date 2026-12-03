package com.fonmap.infrastructure.client.tefas;

import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link TefasClient} JSON ayrıştırma, tarih formatı ve günlük getiri birim testleri.
 */
class TefasClientTest {

    private TefasClient tefasClient;

    @BeforeEach
    void setUp() {
        tefasClient = new TefasClient();
    }

    @Test
    @DisplayName("Epoch Milisaniye Tarih Formatlı TEFAS JSON Yanıtı Ayrıştırma Testi")
    void testParseTefasResponse_EpochMillisDate() {
        String mockJson = """
                {
                  "data": [
                    {
                      "TARIH": "1726952400000",
                      "FIYAT": 3.456789123,
                      "TEDPAYSAYISI": 150000000.0,
                      "PORTFOYBUYUKLUK": 518518350.50
                    }
                  ]
                }
                """;

        List<TefasFundDto> results = tefasClient.parseTefasResponse(mockJson, "THF");

        assertNotNull(results);
        assertEquals(1, results.size());

        TefasFundDto dto = results.get(0);
        assertEquals("THF", dto.getFundCode());
        assertNotNull(dto.getPriceDate());
        // 6 basamağa yuvarlanmış olmalı: 3.456789123 -> 3.456789
        assertEquals(new BigDecimal("3.456789"), dto.getUnitPrice());
        assertEquals(0, new BigDecimal("150000000").compareTo(dto.getOutstandingShares()));
        assertEquals(0, new BigDecimal("518518350.50").compareTo(dto.getTotalPortfolioValue()));
        assertNotNull(dto.getFetchedAt());

        System.out.printf(">>> [TEST BAŞARILI] Epoch Tarihli TEFAS Verisi: Tarih=%s, Fiyat=%s TL%n",
                dto.getPriceDate(), dto.getUnitPrice());
    }

    @Test
    @DisplayName("'dd.MM.yyyy' Metin Formatlı TEFAS JSON Yanıtı Ayrıştırma Testi")
    void testParseTefasResponse_FormattedDateString() {
        String mockJson = """
                {
                  "data": [
                    {
                      "TARIH": "22.09.2026",
                      "FIYAT": 4.125000,
                      "TEDPAYSAYISI": 85000000,
                      "PORTFOYBUYUKLUK": 350625000
                    }
                  ]
                }
                """;

        List<TefasFundDto> results = tefasClient.parseTefasResponse(mockJson, "TLY");

        assertNotNull(results);
        assertEquals(1, results.size());

        TefasFundDto dto = results.get(0);
        assertEquals("TLY", dto.getFundCode());
        assertEquals(LocalDate.of(2026, 9, 22), dto.getPriceDate());
        assertEquals(new BigDecimal("4.125000"), dto.getUnitPrice());

        System.out.printf(">>> [TEST BAŞARILI] Metin Tarihli TEFAS Verisi: Tarih=%s, Fiyat=%s TL%n",
                dto.getPriceDate(), dto.getUnitPrice());
    }

    @Test
    @DisplayName("Çok Günlü Veride Günlük Getiri Oranı (r = (P_t - P_{t-1}) / P_{t-1}) Hesaplama Testi")
    void testDailyReturnCalculation_MultipleDays() {
        String mockJson = """
                {
                  "data": [
                    {
                      "TARIH": "21.09.2026",
                      "FIYAT": 100.000000,
                      "TEDPAYSAYISI": 1000000,
                      "PORTFOYBUYUKLUK": 100000000
                    },
                    {
                      "TARIH": "22.09.2026",
                      "FIYAT": 101.500000,
                      "TEDPAYSAYISI": 1000000,
                      "PORTFOYBUYUKLUK": 101500000
                    }
                  ]
                }
                """;

        List<TefasFundDto> results = tefasClient.parseTefasResponse(mockJson, "TTE");

        assertEquals(2, results.size());
        assertNull(results.get(0).getDailyReturn());
        // (101.5 - 100) / 100 = 0.015000
        assertNotNull(results.get(1).getDailyReturn());
        assertEquals(new BigDecimal("0.015000"), results.get(1).getDailyReturn());

        System.out.printf(">>> [TEST BAŞARILI] TEFAS Resmi Günlük Getiri Hesabı: %%%s (Oran: %s)%n",
                results.get(1).getDailyReturn().multiply(BigDecimal.valueOf(100)),
                results.get(1).getDailyReturn());
    }

    @Test
    @DisplayName("Boş veya Hatalı JSON Geldiğinde Sistemin Çökmemesi (Fail-Safe) Testi")
    void testEmptyAndMalformedJson_SafeHandling() {
        List<TefasFundDto> emptyData = tefasClient.parseTefasResponse("{\"data\": []}", "THF");
        assertTrue(emptyData.isEmpty());

        List<TefasFundDto> nullData = tefasClient.parseTefasResponse(null, "THF");
        assertTrue(nullData.isEmpty());

        List<TefasFundDto> brokenJson = tefasClient.parseTefasResponse("{bozuk_json...}", "THF");
        assertTrue(brokenJson.isEmpty());
    }

    @Test
    @Tag("integration")
    @DisplayName("Canlı TEFAS Birim Pay Fiyatı Çekme Testi (TTE)")
    void testLiveTefasConnection_TTE() {
        try {
            Optional<TefasFundDto> result = tefasClient.fetchLatestFundPrice("TTE");
            if (result.isPresent()) {
                TefasFundDto dto = result.get();
                System.out.printf(">>> [CANLI TEFAS TTE BAŞARILI] Fon: %s | Birim Pay Fiyatı: %s TL | Tarih: %s | Portföy Büyüklüğü: %s TL | Pay Adedi: %s%n",
                        dto.getFundCode(), dto.getUnitPrice(), dto.getPriceDate(), dto.getTotalPortfolioValue(), dto.getOutstandingShares());
                assertNotNull(dto.getUnitPrice(), "TTE birim fiyatı boş olmamalı");
                assertTrue(dto.getUnitPrice().compareTo(BigDecimal.ZERO) > 0, "TTE birim fiyatı 0'dan büyük olmalı");
            } else {
                System.out.println(">>> Canlı TEFAS TTE yanıtı dönmedi (Ağ / Güvenlik filtresi veya bakım modu).");
            }
        } catch (Exception e) {
            System.out.println(">>> Canlı TEFAS TTE bağlantı hatası: " + e.getMessage());
        }
    }

    @Test
    @Tag("integration")
    @DisplayName("Canlı TEFAS Tarihsel Fiyat Çekme Testi (fetchHistoricalPrices - TTE)")
    void testDiscoverHistoricalApi() {
        LocalDate start = LocalDate.of(2026, 8, 1);
        LocalDate end = LocalDate.of(2026, 8, 31);

        List<TefasFundDto> results = tefasClient.fetchHistoricalPrices("TTE", start, end);

        System.out.printf("🎉🎉🎉 [fetchHistoricalPrices TTE] Alınan Gün Sayısı: %d%n", results.size());
        for (int i = 0; i < Math.min(5, results.size()); i++) {
            TefasFundDto d = results.get(i);
            System.out.printf("  -> Tarih: %s | Fiyat: %s TL | Günlük Getiri: %%%s%n",
                    d.getPriceDate(), d.getUnitPrice(),
                    d.getDailyReturn() != null ? d.getDailyReturn().multiply(BigDecimal.valueOf(100)) : "0");
        }

        assertFalse(results.isEmpty(), "TTE Ağustos ayı verisi boş olmamalı!");
        assertTrue(results.size() >= 15, "İşlem günleri en az 15 gün olmalı (Ağustos)");
        assertNotNull(results.get(0).getUnitPrice());
    }

    @Test
    @DisplayName("Dinamik Kurucu Şirket Çıkarımı Testi (Sıfır Hardcode / SPK Şablonu)")
    void testDeduceManagerFromTitle_Generic() {
        String ak = tefasClient.deduceManagerFromTitle("AK PORTFÖY BIST 100 DIŞI ŞİRKETLER HİSSE SENEDİ (TL) FONU (HİSSE SENEDİ YOĞUN FON)");
        assertEquals("Ak Portföy Yönetimi A.Ş.", ak);

        String garanti = tefasClient.deduceManagerFromTitle("GARANTİ BBVA PORTFÖY HİSSE SENEDİ FONU");
        assertEquals("Garanti BBVA Portföy Yönetimi A.Ş.", garanti);

        String is = tefasClient.deduceManagerFromTitle("İŞ PORTFÖY BIST TEKNOLOJİ ENDEKSİ FONU");
        assertEquals("İş Portföy Yönetimi A.Ş.", is);

        String kuveyt = tefasClient.deduceManagerFromTitle("KUVEYT TÜRK PORTFÖY KATILIM FONU");
        assertEquals("Kuveyt Türk Portföy Yönetimi A.Ş.", kuveyt);

        String yeni = tefasClient.deduceManagerFromTitle("XYZ PORTFÖY YENİ NESİL TEKNOLOJİ FONU");
        assertEquals("Xyz Portföy Yönetimi A.Ş.", yeni);
    }

    @Test
    @DisplayName("Modern TEFAS periyot seçimi 3+ ay gerideki başlangıçta 6 aylık periyoda çıkmalı")
    void testSelectModernPeriodMonths() {
        assertEquals(3, TefasClient.selectModernPeriodMonths(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 26)));
        assertEquals(6, TefasClient.selectModernPeriodMonths(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 11, 26)));
        assertEquals(12, TefasClient.selectModernPeriodMonths(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 11, 26)));
    }

    @Test
    @DisplayName("Modern TEFAS JSON yanıtında tarih alanı varsa determineCurrentTefasDate yerine onu okumalı ve Türkçe sayıları doğru parse etmeli")
    void testParseModernTefasResponse_UsesExplicitDateAndTurkishDecimal() {
        String mockJson = """
                {
                  "resultList": [
                    {
                      "tarih": "25.11.2026",
                      "sonFiyat": "1.234,567890",
                      "gunlukGetiri": "1,25",
                      "payAdet": "10.000,00",
                      "portBuyukluk": "12.345.678,90"
                    }
                  ]
                }
                """;

        Optional<TefasFundDto> opt = tefasClient.parseModernTefasResponse(mockJson, "TTE");
        assertTrue(opt.isPresent());
        assertEquals(LocalDate.of(2026, 11, 25), opt.get().getPriceDate());
        assertEquals(0, new BigDecimal("1234.567890").compareTo(opt.get().getUnitPrice()));
        assertEquals(0, new BigDecimal("0.012500").compareTo(opt.get().getDailyReturn()));
        assertEquals(0, new BigDecimal("12345678.90").compareTo(opt.get().getTotalPortfolioValue()));
    }
}
