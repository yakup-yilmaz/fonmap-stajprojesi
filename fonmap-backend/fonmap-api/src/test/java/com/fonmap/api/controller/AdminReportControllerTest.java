package com.fonmap.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fonmap.api.dto.admin.AdminReportDtos.FetchUrlRequest;
import com.fonmap.api.exception.GlobalExceptionHandler;
import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundReport;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundReportRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AdminReportControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private PdfImportService pdfImportService;
    @Mock
    private KapClient kapClient;
    @Mock
    private TefasClient tefasClient;
    @Mock
    private FundRepository fundRepository;
    @Mock
    private FundSnapshotRepository fundSnapshotRepository;
    @Mock
    private FundReportRepository fundReportRepository;
    @Mock
    private HoldingRepository holdingRepository;
    @Mock
    private EstimateRunRepository estimateRunRepository;
    @Mock
    private EstimateDetailRepository estimateDetailRepository;
    @Mock
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;
    @Mock
    private BacktestCacheService backtestCacheService;
    @Mock
    private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Spy
    private Clock clock = Clock.system(ZoneId.of("Europe/Istanbul"));

    @InjectMocks
    private AdminReportController adminReportController;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(adminReportController, "eventPublisher", eventPublisher);

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        mockMvc = MockMvcBuilders.standaloneSetup(adminReportController)
                .setControllerAdvice(new GlobalExceptionHandler(clock))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    @DisplayName("SSRF Koruması: kap.org.tr dışındaki veya HTTP/userinfo/port içeren URL'ler 400 ile engellenmeli")
    void testFetchReportFromUrl_BlocksSsrfUrls() throws Exception {
        List<String> blockedUrls = List.of(
                "http://169.254.169.254/latest/meta-data/",
                "http://localhost:5433/",
                "https://evil.com/fake.pdf",
                "https://kap.org.tr@evil.com/fake.pdf",
                "http://www.kap.org.tr/tr/ek-indir/123",
                "https://www.kap.org.tr:8443/tr/ek-indir/123"
        );

        for (String url : blockedUrls) {
            mockMvc.perform(post("/api/v1/admin/funds/TTE/fetch-report-url")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new FetchUrlRequest(url))))
                    .andExpect(status().isBadRequest());
        }

        verifyNoInteractions(kapClient, pdfImportService);
    }

    @Test
    @DisplayName("SSRF Allowlist: Resmi https://www.kap.org.tr URL'si kabul edilip işlenmeli")
    void testFetchReportFromUrl_AllowsOfficialKapUrl() throws Exception {
        String validUrl = "https://www.kap.org.tr/tr/ek-indir/4028328c";
        KapPdfDto pdfDto = KapPdfDto.builder()
                .fundCode("TTE")
                .content("%PDF-1.4".getBytes())
                .sha256Hash("sha_ok")
                .pdfUrl(validUrl)
                .publishDate(LocalDateTime.of(2026, 11, 5, 10, 0))
                .build();
        FundSnapshot snap = FundSnapshot.builder()
                .id(UUID.randomUUID())
                .snapshotDate(LocalDate.of(2026, 10, 31))
                .totalNetAssetValue(BigDecimal.valueOf(100_000))
                .stockRatio(new BigDecimal("0.95"))
                .viopCashRatio(BigDecimal.ZERO)
                .isSuspicious(false)
                .build();

        when(kapClient.downloadFromUrl("TTE", validUrl)).thenReturn(pdfDto);
        when(pdfImportService.importPdfReportWithResult(any(), eq("TTE"), eq(validUrl), eq("sha_ok"), any(), any()))
                .thenReturn(new PdfImportService.PdfImportResult(snap, false));

        mockMvc.perform(post("/api/v1/admin/funds/TTE/fetch-report-url")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new FetchUrlRequest(validUrl))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fundCode").value("TTE"));
    }

    @Test
    @DisplayName("DELETE /funds/{code}/reports/{reportId} - Tüm bağlı kayıtları FK sırasıyla silip önbellekleri temizlemeli")
    void testDeleteReport_CascadeAndCacheEvict() throws Exception {
        UUID reportId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();

        Fund fund = Fund.builder().code("THF").build();
        FundReport report = FundReport.builder().id(reportId).fund(fund).reportDate(LocalDate.of(2026, 8, 31)).build();
        FundSnapshot snapshot = FundSnapshot.builder().id(snapshotId).fund(fund).report(report).build();

        when(fundReportRepository.findById(reportId)).thenReturn(Optional.of(report));
        when(fundSnapshotRepository.findByReportId(reportId)).thenReturn(Optional.of(snapshot));

        mockMvc.perform(delete("/api/v1/admin/funds/THF/reports/" + reportId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.reportId").value(reportId.toString()));

        verify(estimateDetailRepository).deleteBySnapshotId(snapshotId);
        verify(estimateRunRepository).deleteBySnapshotId(snapshotId);
        verify(dailyHoldingDriftRepository).deleteBySnapshotId(snapshotId);
        verify(holdingRepository).deleteBySnapshotId(snapshotId);
        verify(fundSnapshotRepository).delete(snapshot);
        verify(fundReportRepository).delete(report);
        verify(eventPublisher).publishEvent(new FundStateChangedEvent("THF", "REPORT_DELETED"));
    }

    @Test
    @DisplayName("DELETE /funds/{code}/reports/{reportId} - Başka fonun raporuysa HTTP 400 dönmeli")
    void testDeleteReport_MismatchedFund_Throws400() throws Exception {
        UUID reportId = UUID.randomUUID();
        FundReport report = FundReport.builder().id(reportId).fund(Fund.builder().code("OTHER").build()).build();
        when(fundReportRepository.findById(reportId)).thenReturn(Optional.of(report));

        mockMvc.perform(delete("/api/v1/admin/funds/THF/reports/" + reportId))
                .andExpect(status().isBadRequest());

        verify(fundReportRepository, never()).delete(any());
        verify(backtestCacheService, never()).evict(any());
    }

    @Test
    @DisplayName("POST /funds/{code}/discover-report - Daha yeni rapor varsa çift parse yapmadan içeri aktarmalı")
    void testAutoDiscoverReport_NewerReport_NoDoubleParse() throws Exception {
        Fund fund = Fund.builder().id(UUID.randomUUID()).code("KHA").title("Kuvvetli Hisse").manager("QNB").build();
        FundSnapshot oldSnapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund)
                .snapshotDate(LocalDate.of(2026, 8, 31)).build();
        FundSnapshot newSnapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund)
                .snapshotDate(LocalDate.of(2026, 9, 30)).stockRatio(new BigDecimal("0.88"))
                .totalNetAssetValue(new BigDecimal("55000000")).build();

        KapPdfDto kapPdf = KapPdfDto.builder()
                .fundCode("KHA").content(new byte[]{4, 5, 6}).sha256Hash("sha_sep")
                .pdfUrl("https://kap.org.tr/bildirim/456")
                .publishDate(LocalDateTime.of(2026, 10, 2, 12, 0))
                .disclosurePeriodDate(LocalDate.of(2026, 9, 30))
                .build();
        ParsedPortfolioReportDto parsed = ParsedPortfolioReportDto.builder()
                .fundCode("KHA").reportDate(LocalDate.of(2026, 9, 30)).build();

        when(fundRepository.findByCode("KHA")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findLatestByFundCode(eq("KHA"), any())).thenReturn(List.of(oldSnapshot));
        when(kapClient.fetchPdf(eq("KHA"), any(), any(), any())).thenReturn(kapPdf);
        when(fundReportRepository.findByFundIdAndPdfSha256(fund.getId(), "sha_sep")).thenReturn(Optional.empty());
        when(pdfImportService.parsePortfolioReport(any(), eq("KHA"), eq(LocalDate.of(2026, 10, 2)))).thenReturn(parsed);
        when(pdfImportService.importParsedReport(
                eq(parsed), eq("KHA"), eq("https://kap.org.tr/bildirim/456"),
                eq("sha_sep"), eq(LocalDateTime.of(2026, 10, 2, 12, 0)), eq(LocalDate.of(2026, 9, 30))))
                .thenReturn(new PdfImportService.PdfImportResult(newSnapshot, false));

        mockMvc.perform(post("/api/v1/admin/funds/KHA/discover-report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyImported").value(false))
                .andExpect(jsonPath("$.snapshotDate").value("2026-09-30"));

        verify(pdfImportService, never()).importPdfReportWithResult(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("POST /funds/{code}/discover-report - SHA-256 eşleşiyorsa mevcut portföy korunmalı")
    void testAutoDiscoverReport_Sha256Match_ProtectsPortfolio() throws Exception {
        Fund fund = Fund.builder().id(UUID.randomUUID()).code("KHA").build();
        UUID snapshotId = UUID.randomUUID();
        FundSnapshot activeSnapshot = FundSnapshot.builder().id(snapshotId).fund(fund)
                .snapshotDate(LocalDate.of(2026, 8, 31)).build();
        KapPdfDto kapPdf = KapPdfDto.builder().fundCode("KHA").content(new byte[]{1})
                .sha256Hash("sha_same").source("https://kap.org.tr/bildirim/1").build();

        when(fundRepository.findByCode("KHA")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findLatestByFundCode(eq("KHA"), any())).thenReturn(List.of(activeSnapshot));
        when(kapClient.fetchPdf(eq("KHA"), any(), any(), any())).thenReturn(kapPdf);
        when(fundReportRepository.findByFundIdAndPdfSha256(fund.getId(), "sha_same"))
                .thenReturn(Optional.of(FundReport.builder().build()));
        when(holdingRepository.findBySnapshotIdWithInstrument(snapshotId))
                .thenReturn(List.of(Holding.builder().id(UUID.randomUUID()).snapshot(activeSnapshot).build()));

        mockMvc.perform(post("/api/v1/admin/funds/KHA/discover-report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyImported").value(true));

        verify(pdfImportService, never()).importParsedReport(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("POST /funds/{code}/upload-report - Zaten kayıtlı PDF için alreadyImported=true dönmeli")
    void testUploadPdfReport_AlreadyImported() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "thf.pdf", "application/pdf", "%PDF-1.4".getBytes());
        FundSnapshot existing = FundSnapshot.builder().id(UUID.randomUUID())
                .snapshotDate(LocalDate.of(2026, 9, 30)).totalNetAssetValue(BigDecimal.valueOf(1_000_000))
                .stockRatio(new BigDecimal("0.92")).viopCashRatio(BigDecimal.ZERO).isSuspicious(false).build();

        when(kapClient.calculateSha256(any())).thenReturn("sha_dup");
        when(pdfImportService.importPdfReportWithResult(any(), eq("THF"), eq("MANUAL_UPLOAD:thf.pdf"), eq("sha_dup"), any()))
                .thenReturn(new PdfImportService.PdfImportResult(existing, true));

        mockMvc.perform(multipart("/api/v1/admin/funds/THF/upload-report").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alreadyImported").value(true));
    }
}
