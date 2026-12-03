package com.fonmap.application.service.pdf;

import com.fonmap.application.service.pdf.event.PdfReportImportedEvent;
import com.fonmap.application.service.pdf.exception.DuplicateReportForOtherFundException;
import com.fonmap.domain.entity.*;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.domain.enums.ReportStatus;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.parser.factory.PdfParserFactory;
import com.fonmap.infrastructure.parser.strategy.PdfParserStrategy;
import com.fonmap.infrastructure.parser.strategy.SpkLandscapePdfParser;
import com.fonmap.infrastructure.repository.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * PdfImportService Birim Testleri.
 */
@ExtendWith(MockitoExtension.class)
class PdfImportServiceTest {

    @Mock
    private FundRepository fundRepository;
    @Mock
    private FundReportRepository fundReportRepository;
    @Mock
    private FundSnapshotRepository fundSnapshotRepository;
    @Mock
    private HoldingRepository holdingRepository;
    @Mock
    private InstrumentRepository instrumentRepository;
    @Mock
    private InstrumentAliasRepository instrumentAliasRepository;

    private PdfParserFactory pdfParserFactory;
    private PdfImportService pdfImportService;

    private Fund testFund;

    @BeforeEach
    void setUp() {
        pdfParserFactory = new PdfParserFactory(List.of(new SpkLandscapePdfParser()));
        pdfImportService = new PdfImportService(
                fundRepository,
                fundReportRepository,
                fundSnapshotRepository,
                holdingRepository,
                instrumentRepository,
                instrumentAliasRepository,
                pdfParserFactory
        );

        testFund = Fund.builder()
                .id(UUID.randomUUID())
                .code("THF")
                .title("TERA PORTFÖY HİSSE SENEDİ FONU")
                .manager("TERA PORTFOY YÖNETİMİ A.Ş.")
                .annualFeeRatio(BigDecimal.valueOf(0.025))
                .isActive(true)
                .build();
    }

    @Test
    @Tag("integration")
    @DisplayName("1. Başarılı İçe Aktarma: Mock Rapor ile Snapshot ve Holding Kayıtları")
    void testImportPdfReport_SuccessWithRealSample() throws Exception {
        KapClient kapClient = new KapClient();
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı; yerel PDF testi atlanıyor.");

        KapPdfDto kapPdfDto = kapClient.loadFromLocalSample("THF");
        assertNotNull(kapPdfDto);

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));

        Instrument thyao = Instrument.builder().id(1L).ticker("THYAO").assetClass(AssetClass.EQUITY).currency("TRY").build();
        when(instrumentRepository.findByTicker("THYAO")).thenReturn(Optional.of(thyao));
        when(instrumentRepository.findByTicker(argThat(t -> !"THYAO".equals(t)))).thenReturn(Optional.empty());

        when(fundReportRepository.findByFundIdAndReportDateWithFund(any(), any())).thenReturn(Optional.empty());
        when(fundReportRepository.save(any(FundReport.class))).thenAnswer(i -> {
            FundReport r = i.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });

        when(fundSnapshotRepository.findByReportId(any())).thenReturn(Optional.empty());
        when(fundSnapshotRepository.save(any(FundSnapshot.class))).thenAnswer(i -> {
            FundSnapshot s = i.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });

        when(instrumentRepository.save(any(Instrument.class))).thenAnswer(i -> {
            Instrument ins = i.getArgument(0);
            ins.setId(new Random().nextLong(100, 1000));
            return ins;
        });

        FundSnapshot snapshot = pdfImportService.importPdfReport(
                kapPdfDto.getContent(),
                "THF",
                "https://www.kap.org.tr/tr/BildirimPdf/12345",
                kapPdfDto.getSha256Hash(),
                null
        );

        assertNotNull(snapshot);
        assertEquals(testFund, snapshot.getFund());
        assertNotNull(snapshot.getSnapshotDate());
        assertTrue(snapshot.getTotalNetAssetValue().compareTo(BigDecimal.ZERO) > 0);

        ArgumentCaptor<List<Holding>> holdingsCaptor = ArgumentCaptor.forClass(List.class);
        verify(holdingRepository, times(1)).saveAll(holdingsCaptor.capture());
        List<Holding> savedHoldings = holdingsCaptor.getValue();

        assertFalse(savedHoldings.isEmpty());
        System.out.printf(">>> [TEST BAŞARILI] Kaydedilen Toplam Holding Sayısı: %d%n", savedHoldings.size());
    }

    @Test
    @DisplayName("2. Idempotency Testi: Aynı SHA256 Daha Önce Kaydedildiyse Tekrar Parse Edilmemeli")
    void testImportPdfReport_Idempotency() throws Exception {
        String existingSha = "abc123sha256hash";
        UUID reportId = UUID.randomUUID();
        FundReport existingReport = FundReport.builder().id(reportId).fund(testFund).pdfSha256(existingSha).build();
        FundSnapshot existingSnapshot = FundSnapshot.builder().id(UUID.randomUUID()).report(existingReport).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));
        when(fundReportRepository.findByFundIdAndPdfSha256(testFund.getId(), existingSha))
                .thenReturn(Optional.of(existingReport));
        when(fundSnapshotRepository.findByReportId(reportId)).thenReturn(Optional.of(existingSnapshot));

        byte[] dummyPdf = new byte[]{1, 2, 3};
        FundSnapshot result = pdfImportService.importPdfReport(dummyPdf, "THF", "url", existingSha, null);

        assertSame(existingSnapshot, result);
        verify(holdingRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("3. Hata Senaryosu: Geçersiz / Kayıtsız Fon Kodu")
    void testImportPdfReport_UnknownFund() {
        when(fundRepository.findByCode("XYZ")).thenReturn(Optional.empty());

        byte[] dummyPdf = new byte[]{1, 2, 3};
        assertThrows(IllegalArgumentException.class, () ->
                pdfImportService.importPdfReport(dummyPdf, "XYZ", null, null, null));
    }

    @Test
    @Tag("integration")
    @DisplayName("4. Dry-Run Önizleme: DB'ye Yazmadan Zengin Varlık Kırılımı Döner")
    void testPreviewPdfReport_DryRunSuccess() throws Exception {
        KapClient kapClient = new KapClient();
        Assumptions.assumeTrue(kapClient.hasLocalSamples(),
                "'samples/' klasörü bulunamadı; yerel PDF testi atlanıyor.");

        KapPdfDto kapPdfDto = kapClient.loadFromLocalSample("THF");
        assertNotNull(kapPdfDto);

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));

        com.fonmap.application.service.pdf.dto.PdfPreviewResponse preview =
                pdfImportService.previewPdfReport(kapPdfDto.getContent(), "THF");

        assertNotNull(preview);
        assertEquals("THF", preview.getFundCode());
        assertNotNull(preview.getDetectedParserStrategy());
        assertTrue(preview.getTotalItemsCount() > 0);
        assertNotNull(preview.getTotalPortfolioWeight());
        assertNotNull(preview.getAssetBreakdown());
        assertNotNull(preview.getAssetBreakdown().getEquity());
        assertNotNull(preview.getHoldings());
        assertFalse(preview.getHoldings().isEmpty());

        verify(fundSnapshotRepository, never()).save(any());
        verify(holdingRepository, never()).saveAll(any());
        verify(fundReportRepository, never()).save(any());
    }

    @Test
    @DisplayName("5. Tarih Kilidi Testi: Rapor Tarihi Null ise IllegalArgumentException Fırlatılmalı")
    void testImportPdfReport_ThrowsWhenReportDateIsNull() {
        PdfParserStrategy mockStrategy = mock(PdfParserStrategy.class);
        when(mockStrategy.supports(any(), any())).thenReturn(true);
        when(mockStrategy.getStrategyName()).thenReturn("MOCK_STRATEGY");

        ParsedPortfolioReportDto reportWithoutDate = ParsedPortfolioReportDto.builder()
                .fundCode("THF")
                .reportDate(null)
                .totalNetAssetValue(BigDecimal.valueOf(10_000_000))
                .holdings(List.of(
                        ParsedHoldingDto.builder().ticker("THYAO").weightRatio(new BigDecimal("0.20")).build(),
                        ParsedHoldingDto.builder().ticker("ASELS").weightRatio(new BigDecimal("0.30")).build(),
                        ParsedHoldingDto.builder().ticker("EREGL").weightRatio(new BigDecimal("0.50")).build()
                ))
                .build();

        try {
            when(mockStrategy.parse(any(), any())).thenReturn(reportWithoutDate);
        } catch (Exception ignored) {}

        PdfParserFactory customFactory = new PdfParserFactory(List.of(mockStrategy));
        PdfImportService service = new PdfImportService(
                fundRepository, fundReportRepository, fundSnapshotRepository,
                holdingRepository, instrumentRepository, instrumentAliasRepository,
                customFactory
        );

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () ->
                service.importPdfReport(new byte[]{1, 2, 3}, "THF", "url", "sha", null));

        assertTrue(ex.getMessage().contains("rapor tarihi tespit edilemedi"));
    }

    @Test
    @DisplayName("6. Çapraz Fon SHA-256 Koruması: Başka aktif fona ait PDF hash'i DuplicateReportForOtherFundException fırlatmalı")
    void testImportPdfReport_CrossFundShaCollision_Throws409Exception() {
        Fund otherFund = Fund.builder().id(UUID.randomUUID()).code("TTE").build();
        FundReport existingReport = FundReport.builder()
                .id(UUID.randomUUID())
                .fund(otherFund)
                .pdfSha256("shared_sha256")
                .build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));
        when(fundReportRepository.findByFundIdAndPdfSha256(testFund.getId(), "shared_sha256"))
                .thenReturn(Optional.empty());
        when(fundReportRepository.findActiveByPdfSha256("shared_sha256"))
                .thenReturn(List.of(existingReport));

        DuplicateReportForOtherFundException ex = assertThrows(DuplicateReportForOtherFundException.class, () ->
                pdfImportService.importPdfReport(new byte[]{1, 2, 3}, "THF", "url", "shared_sha256", null));

        assertEquals("TTE", ex.getExistingFundCode());
    }

    @Test
    @DisplayName("7. Yeni Oluşturulan Alias isApproved=false Olmalı ve Post-Commit Event Yayınlanmalı")
    void testImportParsedReport_CreatesUnapprovedAlias_AndPublishesEvent() throws Exception {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ReflectionTestUtils.setField(pdfImportService, "eventPublisher", publisher);

        UUID snapshotId = UUID.randomUUID();
        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(testFund));
        when(fundReportRepository.findByFundIdAndReportDateWithFund(any(), any())).thenReturn(Optional.empty());
        when(fundReportRepository.save(any(FundReport.class))).thenAnswer(i -> {
            FundReport r = i.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });
        when(fundSnapshotRepository.findByReportId(any())).thenReturn(Optional.empty());
        when(fundSnapshotRepository.save(any(FundSnapshot.class))).thenAnswer(i -> {
            FundSnapshot s = i.getArgument(0);
            s.setId(snapshotId);
            return s;
        });
        when(instrumentRepository.findByTicker("YENIH")).thenReturn(Optional.empty());
        when(instrumentAliasRepository.findByRawNameWithInstrument("YENI HISSE A.S.")).thenReturn(Optional.empty());
        when(instrumentRepository.save(any(Instrument.class))).thenAnswer(i -> {
            Instrument ins = i.getArgument(0);
            ins.setId(999L);
            return ins;
        });

        ParsedPortfolioReportDto parsedWithNullDate = ParsedPortfolioReportDto.builder()
                .fundCode("THF")
                .reportDate(null)
                .totalNetAssetValue(BigDecimal.valueOf(10_000_000))
                .holdings(List.of(
                        ParsedHoldingDto.builder()
                                .ticker("YENIH")
                                .securityName("YENI HISSE A.S.")
                                .weightRatio(new BigDecimal("1.00"))
                                .totalValue(BigDecimal.valueOf(10_000_000))
                                .build()
                ))
                .build();

        LocalDate kapPeriodDate = LocalDate.of(2026, 10, 31);
        PdfImportService.PdfImportResult result = pdfImportService.importParsedReport(
                parsedWithNullDate, "THF", "https://kap.org.tr/ek/1", "sha_new",
                LocalDateTime.of(2026, 11, 2, 10, 0), kapPeriodDate);

        assertFalse(result.alreadyImported());
        assertEquals(kapPeriodDate, result.snapshot().getSnapshotDate());

        ArgumentCaptor<InstrumentAlias> aliasCaptor = ArgumentCaptor.forClass(InstrumentAlias.class);
        verify(instrumentAliasRepository).save(aliasCaptor.capture());
        assertFalse(aliasCaptor.getValue().getIsApproved(), "Otomatik üretilen alias admin onayı beklemelidir");

        verify(publisher).publishEvent(new PdfReportImportedEvent(snapshotId, "THF"));
    }
}

