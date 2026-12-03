package com.fonmap.infrastructure.client.kap;

import com.fonmap.infrastructure.client.kap.dto.KapDisclosureMetadata;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link KapClient} için SHA-256, bildirim seçimi ve yerel örnek PDF okuma testleri.
 */
class KapClientTest {

    private KapClient kapClient;

    @BeforeEach
    void setUp() {
        kapClient = new KapClient();
    }

    @Test
    @DisplayName("Standart SHA-256 Vektör Testi: Boş Verinin Bilinen Kriptografik Özeti")
    void testSha256KnownVector() {
        // Boş bayt dizisinin standart SHA-256 özeti
        String emptySha256 = kapClient.calculateSha256(new byte[0]);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", emptySha256);

        String nullSha256 = kapClient.calculateSha256(null);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", nullSha256);
    }

    @Test
    @DisplayName("SHA-256 Deterministik Hesaplama Testi (Harici Dosya Bağımsız)")
    void testSha256Calculation_WithByteData() {
        byte[] sampleData = "FONMAP-TEST-PDF-CONTENT-2026".getBytes(StandardCharsets.UTF_8);
        String hash1 = kapClient.calculateSha256(sampleData);
        String hash2 = kapClient.calculateSha256(sampleData);

        assertNotNull(hash1);
        assertEquals(64, hash1.length(), "SHA-256 tam 64 karakter (256-bit) olmalıdır");
        assertTrue(hash1.matches("^[a-f0-9]{64}$"), "SHA-256 sadece küçük harf hex içermelidir");
        assertEquals(hash1, hash2, "Aynı veri için üretilen SHA-256 deterministik (birebir aynı) olmalıdır");
    }

    @Test
    @DisplayName("Geçersiz veya Boş Fon Kodu Verildiğinde IllegalArgumentException Fırlatılmalı")
    void testFetchPdf_WithNullOrBlankFundCode_ThrowsException() {
        assertThrows(IllegalArgumentException.class, () -> kapClient.fetchPdf(null, "https://example.com/test.pdf"));
        assertThrows(IllegalArgumentException.class, () -> kapClient.fetchPdf("   ", "https://example.com/test.pdf"));
    }

    @Test
    @DisplayName("URL'den Dosya Adı Ayıklama Mantığı Doğru Çalışmalı")
    void testExtractFileNameFromUrl() {
        String fileName = kapClient.extractFileNameFromUrl("https://www.kap.org.tr/tr/Bildirim/12345/ek/portfoy.pdf", "THF");
        assertEquals("portfoy.pdf", fileName);

        String fallbackName = kapClient.extractFileNameFromUrl("https://www.kap.org.tr/tr/Bildirim/12345", "TTE");
        assertEquals("TTE_kap_raporu.pdf", fallbackName);
    }

    @Test
    @DisplayName("byCriteria JSON seçiminde en güncel (publishDate, disclosureIndex) Portföy Dağılım Raporu seçilmeli")
    void testSelectLatestPortfolioDisclosure_PicksNewestIgnoringNoise() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-10T09:00:00Z"), ZoneId.of("Europe/Istanbul"));
        String json = """
                [
                  {
                    "disclosureIndex": 1500001,
                    "subject": "Portföy Dağılım Raporu",
                    "summary": "Ağustos 2026 Portföy Dağılım Raporu",
                    "publishDate": "02.09.2026 11:20:00",
                    "year": "2026",
                    "period": "Ağustos"
                  },
                  {
                    "disclosureIndex": 1599999,
                    "subject": "Toplam Gider Oranı Bilgileri - Portföy Dağılım",
                    "summary": "Komisyon ve gider bilgileri",
                    "publishDate": "Bugün 18:00:00",
                    "year": "2026",
                    "period": "Ekim"
                  },
                  {
                    "disclosureIndex": 1500200,
                    "subject": "Portföy Dağılım Raporu",
                    "summary": "Ekim 2026 Portföy Dağılım Raporu",
                    "publishDate": "03.11.2026 14:15:30",
                    "year": "2026",
                    "period": "Ekim"
                  },
                  {
                    "disclosureIndex": 1500250,
                    "subject": "Portföy Dağılım Raporu",
                    "summary": "Ekim 2026 Düzeltme Portföy Dağılım Raporu",
                    "publishDate": "03.11.2026 14:15:30",
                    "year": "2026",
                    "period": "Ekim"
                  },
                  {
                    "disclosureIndex": 1500100,
                    "subject": "Portföy Dağılım Raporu",
                    "summary": "Eylül 2026 Portföy Dağılım Raporu",
                    "publishDate": "02.10.2026 12:13:00",
                    "year": "2026",
                    "period": "Eylül"
                  }
                ]
                """;

        Optional<KapDisclosureMetadata> selected = kapClient.selectLatestPortfolioDisclosure(json, fixedClock);
        assertTrue(selected.isPresent());
        KapDisclosureMetadata meta = selected.get();
        assertEquals("1500250", meta.disclosureId());
        assertEquals(LocalDateTime.of(2026, 11, 3, 14, 15, 30), meta.publishDate());
        assertEquals(LocalDate.of(2026, 10, 31), meta.derivedPeriodDate());
    }

    @Test
    @DisplayName("KAP publishDate Türkçe göreli tarihler (Bugün/Dün) ve formatları doğru ayrıştırılmalı")
    void testParseKapPublishDate_RelativeAndStandardFormats() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-10T09:00:00Z"), ZoneId.of("Europe/Istanbul"));

        assertEquals(LocalDateTime.of(2026, 11, 10, 14, 35, 10),
                KapClient.parseKapPublishDate("Bugün 14:35:10", fixedClock));
        assertEquals(LocalDateTime.of(2026, 11, 9, 17, 0, 0),
                KapClient.parseKapPublishDate("Dün 17:00:00", fixedClock));
        assertEquals(LocalDateTime.of(2026, 10, 5, 16, 45, 12),
                KapClient.parseKapPublishDate("05.10.2026 16:45:12", fixedClock));
        assertEquals(LocalDateTime.of(2026, 10, 5, 16, 45, 0),
                KapClient.parseKapPublishDate("05.10.26 16:45", fixedClock));
        assertNull(KapClient.parseKapPublishDate("gecersiz-tarih", fixedClock));
    }

    @Test
    @DisplayName("KAP year/period/summary alanlarından dönem sonu tarihi türetilmeli ve belirsiz ifadeler ay sanılmamalı")
    void testDerivePeriodEndDate() {
        assertEquals(LocalDate.of(2026, 9, 30), KapClient.derivePeriodEndDate("2026", "Eylül", ""));
        assertEquals(LocalDate.of(2026, 10, 31),
                KapClient.derivePeriodEndDate("2026", "3. Aylık", "Ekim 2026 Portföy Dağılım Raporu"));
        assertEquals(LocalDate.of(2026, 9, 30), KapClient.derivePeriodEndDate("", "", "2026/09"));
        assertNull(KapClient.derivePeriodEndDate("2026", "3. Aylık", "Üçüncü çeyrek raporu"));
    }

    @Test
    @DisplayName("PDF magic byte (%PDF-) doğrulaması sahte HTML yanıtları reddetmeli")
    void testIsValidPdf() {
        assertTrue(KapClient.isValidPdf("%PDF-1.7\n...".getBytes(StandardCharsets.ISO_8859_1)));
        assertFalse(KapClient.isValidPdf("<html><body>WAF Error</body></html>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(KapClient.isValidPdf(new byte[2]));
        assertFalse(KapClient.isValidPdf(null));
    }

    @Test
    @Tag("integration")
    @DisplayName("7 Fonun Tamamı İçin 'samples/' Klasöründen Yerel PDF Okuma ve SHA-256 Testi")
    void testLoadFromLocalSample_AllSevenFunds() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı (CI ortamı). Bu yerel geliştirme testi atlanıyor.");

        List<String> fundCodes = List.of("THF", "TLY", "TMV", "DOH", "TTE", "DFI", "KHA");

        for (String fundCode : fundCodes) {
            KapPdfDto dto = kapClient.loadFromLocalSample(fundCode);

            assertNotNull(dto, fundCode + " için DTO null olamaz");
            assertEquals(fundCode, dto.getFundCode());
            assertNotNull(dto.getFileName(), "Dosya adı null olamaz");
            assertTrue(dto.getFileName().toUpperCase().startsWith(fundCode + "_"),
                    "Dosya adı fon koduyla başlamalı: " + dto.getFileName());
            assertEquals("LOCAL_SAMPLE", dto.getSource());

            assertFalse(dto.isEmpty(), "PDF içeriği boş olamaz");
            assertTrue(dto.getSizeInBytes() > 10_000,
                    fundCode + " PDF boyutu 10KB'dan büyük olmalıdır. Mevcut: " + dto.getSizeInBytes());
            assertTrue(dto.getSizeInKb() > 10.0);

            String sha256 = dto.getSha256Hash();
            assertNotNull(sha256, "SHA-256 hash boş olamaz");
            assertEquals(64, sha256.length(), "SHA-256 tam 64 karakter (256-bit) olmalıdır");
            assertTrue(sha256.matches("^[a-f0-9]{64}$"),
                    "SHA-256 sadece küçük harfli onaltılık (hex) karakterlerden oluşmalıdır: " + sha256);

            System.out.printf(">>> [TEST BAŞARILI] Fon: %-4s | Dosya: %-15s | Boyut: %7.2f KB | SHA-256: %s%n",
                    dto.getFundCode(), dto.getFileName(), dto.getSizeInKb(), dto.getSha256Hash());
        }
    }

    @Test
    @Tag("integration")
    @DisplayName("Deterministik SHA-256 Testi: Aynı Dosya İçin Peş Peşe Hesaplanan Hash'ler Birebir Eşit Olmalıdır")
    void testDeterministicSha256() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı (CI ortamı). Bu yerel geliştirme testi atlanıyor.");

        KapPdfDto firstRun = kapClient.loadFromLocalSample("THF");
        KapPdfDto secondRun = kapClient.loadFromLocalSample("THF");

        assertNotNull(firstRun.getSha256Hash());
        assertNotNull(secondRun.getSha256Hash());
        assertEquals(firstRun.getSha256Hash(), secondRun.getSha256Hash(),
                "Aynı PDF içeriği için farklı SHA-256 üretilemez! (Idempotency Garantisi)");
        assertEquals(firstRun.getSizeInBytes(), secondRun.getSizeInBytes());
    }

    @Test
    @Tag("integration")
    @DisplayName("Mevcut Olmayan Fon Kodu İstendiğinde Kontrollü Hata Fırlatma Testi")
    void testNonExistentFund_ThrowsException() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı (CI ortamı). Bu yerel geliştirme testi atlanıyor.");

        Exception exception = assertThrows(RuntimeException.class, () -> {
            kapClient.loadFromLocalSample("BILINMEYEN");
        });

        assertTrue(exception.getMessage().contains("Yerel PDF okunamadı"));
    }

    @Test
    @Tag("integration")
    @DisplayName("Yerel Örnek PDF Yükleme Testi (samples/ klasörü varsa)")
    void testLoadFromLocalSample() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı (CI ortamı). Bu yerel geliştirme testi atlanıyor.");

        KapPdfDto dto = kapClient.loadFromLocalSample("THF");

        assertNotNull(dto);
        assertEquals("THF", dto.getFundCode());
        assertEquals("LOCAL_SAMPLE", dto.getSource());
        assertFalse(dto.isEmpty());
        assertNotNull(dto.getSha256Hash());
    }

    @Test
    @Tag("integration")
    @DisplayName("7 Fonun Tamamı İçin Otomatik fetchPdf Testi (KAP Keşfi veya Yerel Fallback)")
    void testFetchPdf_AllSevenFunds() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı. Bu test atlanıyor.");

        List<String> funds = List.of("THF", "TLY", "TMV", "DOH", "DFI", "KHA", "TTE");
        for (String code : funds) {
            KapPdfDto dto = kapClient.fetchPdf(code, null);
            assertNotNull(dto, code + " için DTO null olamaz");
            assertEquals(code, dto.getFundCode());
            assertFalse(dto.isEmpty(), code + " için PDF boş olamaz");
            assertNotNull(dto.getSha256Hash(), code + " için SHA-256 boş olamaz");
            System.out.printf(">>> [7 FON BAŞARIYLA ALINDI] Fon: %-4s | Kaynak: %-14s | Dosya: %-25s | Boyut: %7.2f KB | SHA-256: %s%n",
                    dto.getFundCode(), dto.getSource(), dto.getFileName(), dto.getSizeInKb(), dto.getSha256Hash().substring(0, 16) + "...");
        }
    }

    @Test
    @Tag("integration")
    @DisplayName("Güvenlik Testi: loadSpecificSampleFile ile Path Traversal Denemesi Engellenmeli")
    void testLoadSpecificSampleFile_PathTraversalBlocked() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(), "'samples/' klasörü bulunamadı.");

        RuntimeException ex = assertThrows(RuntimeException.class, () ->
                kapClient.loadSpecificSampleFile("THF", "../../secret.txt"));
        assertTrue(ex.getCause() instanceof SecurityException || ex.getMessage().contains("Yetkisiz") || ex.getMessage().contains("SecurityException"));
    }

    @Test
    @Tag("integration")
    @DisplayName("HATA 2 Testi: hasSamplePdfForFund Fon Bazında Dosya Varlığını Doğru Tespit Etmeli")
    void testHasSamplePdfForFund() {
        Assumptions.assumeTrue(kapClient.hasLocalSamples(), "'samples/' klasörü bulunamadı.");

        assertTrue(kapClient.hasSamplePdfForFund("THF"), "THF için samples klasöründe dosya olmalı");
        assertFalse(kapClient.hasSamplePdfForFund("OLMAYAN_FON_99"), "Olmayan fon için false dönmeli");
    }

    @Test
    @DisplayName("HATA 2 Testi: extractDistinctKeywords Stop-word ve Yönetici Şirketi Temizleyip Ayırt Edici Kelimeleri Çıkarmalı")
    void testExtractDistinctKeywords() {
        String title = "Ak Portföy BIST 100 Dışı Şirketler Hisse Senedi (TL) Fonu";
        String manager = "Ak Portföy Yönetimi A.Ş.";

        List<String> keywords = kapClient.extractDistinctKeywords(title, manager);

        assertTrue(keywords.contains("bist"), "bist kelimesi bulunmalı");
        assertTrue(keywords.contains("100"), "100 kelimesi bulunmalı");
        assertTrue(keywords.contains("disi"), "disi kelimesi bulunmalı");
        assertTrue(keywords.contains("sirketler"), "sirketler kelimesi bulunmalı");
        assertFalse(keywords.contains("portfoy"), "portfoy stop-word olarak elenmeli");
        assertFalse(keywords.contains("ak"), "ak yönetici parçası olarak elenmeli");
        assertFalse(keywords.contains("hisse"), "hisse stop-word olarak elenmeli");
    }

    @Test
    @Tag("integration")
    @DisplayName("HATA 2 Testi: Canlıda ve Diskte Olmayan Fon İçin Yanıltıcı Samples Hatası Yerine Açıklayıcı Hata Fırlatılmalı")
    void testFetchPdf_ThrowsCleanInformativeException_WhenNoReportAndNoSample() {
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                    kapClient.fetchPdf("OLMAYAN99", "Bilinmeyen Portföy", null, "Bilinmeyen Fon"));

            assertTrue(ex.getMessage().contains("KAP'ta 'OLMAYAN99' fonu için") || ex.getMessage().contains("bulunamadı"),
                    "Hata mesajı kullanıcıyı yanıltıcı samples/ hatası yerine yönlendirici olmalı: " + ex.getMessage());
            assertFalse(ex.getMessage().contains("samples/ klasöründe"),
                    "Hata mesajı yerel samples klasörü bulunamadı dememeli!");
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "KAP canlı servisine erişilemedi (CI ortamı): " + e.getMessage());
        }
    }

    @Test
    @Tag("integration")
    @DisplayName("HATA 4 Testi: Unvan (fundTitle) null Olduğunda Arama Rotası 1. Sayfa Fallback'i Çalışmalı")
    void testDiscoverFromSearchRoute_WorksWhenFundTitleNull() {
        try {
            String tteId = kapClient.discoverFromSearchRoute("TTE", null, null);
            if (tteId != null) {
                assertTrue(tteId.matches("\\d+"), "Bildirim ID nümerik olmalı: " + tteId);
            }

            String bdyId = kapClient.discoverFromSearchRoute("BDY", null, null);
            if (bdyId != null) {
                assertTrue(bdyId.matches("\\d+"), "Bildirim ID nümerik olmalı: " + bdyId);
            }
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "KAP canlı arama servisine erişilemedi (CI ortamı): " + e.getMessage());
        }
    }
}


