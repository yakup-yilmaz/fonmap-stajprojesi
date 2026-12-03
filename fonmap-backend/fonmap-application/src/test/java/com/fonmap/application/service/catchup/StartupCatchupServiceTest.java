package com.fonmap.application.service.catchup;

import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.application.service.drift.WeightDriftExecutionTracker;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.application.service.reconciliation.ReconciliationService;
import com.fonmap.application.service.reconciliation.dto.ReconciliationDto;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.enums.ReportStatus;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StartupCatchupServiceTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Mock
    private FundRepository fundRepository;

    @Mock
    private ReconciliationService reconciliationService;

    @Mock
    private ReconciliationResultRepository reconciliationResultRepository;

    @Mock
    private MarketHolidayRepository marketHolidayRepository;

    @Mock
    private WeightDriftService weightDriftService;

    @Mock
    private WeightDriftExecutionTracker weightDriftExecutionTracker;

    @Mock
    private com.fonmap.infrastructure.repository.FundReportRepository fundReportRepository;

    @Mock
    private com.fonmap.infrastructure.client.kap.KapClient kapClient;

    @Mock
    private PdfImportService pdfImportService;

    private StartupCatchupService startupCatchupService;
    private Clock fixedClock;

    private Fund sampleFund;
    private UUID fundId;

    @BeforeEach
    void setUp() {
        fundId = UUID.randomUUID();
        sampleFund = Fund.builder()
                .id(fundId)
                .code("TTE")
                .title("İş Portföy BİST Teknoloji Fonu")
                .manager("İş Portföy Yönetimi A.Ş.")
                .isActive(true)
                .build();

        fixedClock = Clock.fixed(Instant.parse("2026-10-16T07:30:00Z"), ISTANBUL); // 10:30 TRT (Cuma)
        startupCatchupService = new StartupCatchupService(
                fundRepository,
                reconciliationService,
                reconciliationResultRepository,
                marketHolidayRepository,
                weightDriftService,
                weightDriftExecutionTracker,
                fundReportRepository,
                kapClient,
                pdfImportService,
                fixedClock
        );
    }

    @Test
    @DisplayName("İdempotency Testi: Son mutabakat güncelse hiçbir dış çağrı yapılmadan atlanmalıdır")
    void testCatchupMissingReconciliations_AlreadyUpToDate_SkipsImmediately() {
        LocalDate targetTradingDate = startupCatchupService.determineLastCompletedTradingDate(LocalDateTime.now(fixedClock));

        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund));
        when(reconciliationResultRepository.findLatestVerifiedDateByFundId(fundId))
                .thenReturn(Optional.of(targetTradingDate));

        startupCatchupService.catchupMissingReconciliations();

        verify(reconciliationService, never()).reconcileFund(anyString(), any(LocalDate.class));
    }

    @Test
    @DisplayName("Çok Günlük Telafi Testi: 5 iş günü kapalı kalmışsa aradaki seansları kronolojik telafi etmelidir")
    void testCatchupMissingReconciliations_MultiDayGap_ReconcilesChronologically() {
        LocalDate lastVerifiedDate = LocalDate.of(2026, 10, 9);

        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund));
        when(reconciliationResultRepository.findLatestVerifiedDateByFundId(fundId))
                .thenReturn(Optional.of(lastVerifiedDate));

        when(reconciliationResultRepository.findByFundIdAndDateWithFund(eq(fundId), any(LocalDate.class)))
                .thenReturn(Optional.empty());

        when(reconciliationService.reconcileFund(eq("TTE"), any(LocalDate.class)))
                .thenReturn(ReconciliationDto.builder()
                        .fundCode("TTE")
                        .predictedReturn(new BigDecimal("0.0150"))
                        .actualReturn(new BigDecimal("0.0155"))
                        .errorDiff(new BigDecimal("-0.0005"))
                        .isVerified(true)
                        .build());

        startupCatchupService.catchupMissingReconciliations();

        verify(reconciliationService, atLeastOnce()).reconcileFund(eq("TTE"), any(LocalDate.class));
    }

    @Test
    @DisplayName("Sabah Ağırlık Kayması İdempotency Testi: Zaten yapılmışsa veya tatilse atlamalıdır")
    void testCatchupMorningWeightDrift_AlreadyCalibrated_Skips() {
        when(weightDriftExecutionTracker.isCalibratedForDate(LocalDate.of(2026, 10, 16))).thenReturn(true);

        startupCatchupService.catchupMorningWeightDriftIfMissed();

        verify(weightDriftService, never()).calibrateAndSaveDriftForLatestFundSnapshot(anyString(), any(LocalDate.class));
    }

    @Test
    @DisplayName("Sabah 09:50 Öncesi Ağırlık Kayması Telafisi Çalışmamalı")
    void testCatchupMorningWeightDrift_BeforeSchedule_Skips() {
        Clock earlyClock = Clock.fixed(Instant.parse("2026-10-16T06:15:00Z"), ISTANBUL); // 09:15 TRT
        StartupCatchupService earlyService = new StartupCatchupService(
                fundRepository, reconciliationService, reconciliationResultRepository,
                marketHolidayRepository, weightDriftService, weightDriftExecutionTracker,
                fundReportRepository, kapClient, pdfImportService, earlyClock);

        earlyService.catchupMorningWeightDriftIfMissed();

        verify(weightDriftService, never()).calibrateAndSaveDriftForLatestFundSnapshot(anyString(), any(LocalDate.class));
        verify(weightDriftExecutionTracker, never()).markCalibrated(any());
    }

    @Test
    @DisplayName("Yarım Gün Tatillerde İşlem Günü Kabul Edilip Telafi Çalışmalı")
    void testCatchupMorningWeightDrift_HalfDayIsTradingDay() {
        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(LocalDate.of(2026, 10, 16))).thenReturn(false);
        when(weightDriftExecutionTracker.isCalibratedForDate(LocalDate.of(2026, 10, 16))).thenReturn(false);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund));
        when(weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot("TTE", LocalDate.of(2026, 10, 16)))
                .thenReturn(List.of(com.fonmap.application.service.drift.dto.DriftedHoldingDto.builder()
                        .ticker("ASELS")
                        .build()));

        startupCatchupService.catchupMorningWeightDriftIfMissed();

        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("TTE", LocalDate.of(2026, 10, 16));
        verify(weightDriftExecutionTracker).markCalibrated(LocalDate.of(2026, 10, 16));
    }

    @Test
    @DisplayName("KAP Eksik Rapor Telafi Testi: Hedef ayın PARSED raporu varsa KAP taranmadan atlamalıdır")
    void testCatchupMissingKapReports_WhenTargetMonthParsedExists_Skips() {
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund));
        when(fundReportRepository.existsByFundIdAndStatusAndReportDateBetween(
                fundId, ReportStatus.PARSED, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(true);

        startupCatchupService.catchupMissingKapReportsIfMissed();

        verify(kapClient, never()).fetchPdf(any(), any(), any(), any());
    }

    @Test
    @DisplayName("KAP Eksik Rapor Telafi Testi: Sadece önceki aylar varsa hedef ay için KAP taranmalı ve gerçek publishDate aktarılmalı")
    void testCatchupMissingKapReports_WhenOnlyOlderMonthsExist_CrawlsAndImports() throws Exception {
        LocalDateTime kapPublishTime = LocalDateTime.of(2026, 10, 2, 12, 13);
        LocalDate periodDate = LocalDate.of(2026, 9, 30);

        KapPdfDto pdfDto = KapPdfDto.builder()
                .fundCode("TTE")
                .content(new byte[]{1, 2, 3})
                .sha256Hash("sha_tte_sep")
                .pdfUrl("https://www.kap.org.tr/tr/api/file/download/abc")
                .source("KAP_AUTOMATED")
                .publishDate(kapPublishTime)
                .disclosurePeriodDate(periodDate)
                .build();

        FundSnapshot importedSnapshot = FundSnapshot.builder()
                .id(UUID.randomUUID())
                .snapshotDate(periodDate)
                .totalNetAssetValue(BigDecimal.valueOf(1_000_000))
                .build();

        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund));
        when(fundReportRepository.existsByFundIdAndStatusAndReportDateBetween(
                fundId, ReportStatus.PARSED, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(false);
        when(kapClient.fetchPdf("TTE", sampleFund.getManager(), null, sampleFund.getTitle())).thenReturn(pdfDto);
        when(pdfImportService.importPdfReportWithResult(
                pdfDto.getContent(),
                "TTE",
                "https://www.kap.org.tr/tr/api/file/download/abc",
                "sha_tte_sep",
                kapPublishTime,
                periodDate))
                .thenReturn(new PdfImportService.PdfImportResult(importedSnapshot, false));

        int count = startupCatchupService.crawlAndImportMissingKapReports("CATCHUP");

        assertEquals(1, count);
        verify(pdfImportService).importPdfReportWithResult(
                pdfDto.getContent(), "TTE",
                "https://www.kap.org.tr/tr/api/file/download/abc",
                "sha_tte_sep", kapPublishTime, periodDate);
    }

    @Test
    @DisplayName("Geri Yükleme Telafisi: Tek fon için KAP -> Drift -> Anlık Tahmin (+ Cache Evict) -> Son 15 Gün TEFAS sırasıyla çalışmalı")
    void testRunSingleFundRestoreCatchup_ExecutesAllFourSteps() throws Exception {
        ReturnCalculationService returnCalc = mock(ReturnCalculationService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ReflectionTestUtils.setField(startupCatchupService, "returnCalculationService", returnCalc);
        ReflectionTestUtils.setField(startupCatchupService, "eventPublisher", publisher);

        when(fundRepository.findActiveByCode("TTE")).thenReturn(Optional.of(sampleFund));
        when(fundReportRepository.existsByFundIdAndStatusAndReportDateBetween(
                fundId, ReportStatus.PARSED, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(true);
        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(any())).thenReturn(false);
        when(reconciliationResultRepository.findLatestVerifiedDateByFundId(fundId))
                .thenReturn(Optional.of(LocalDate.of(2026, 10, 14)));
        when(reconciliationResultRepository.findByFundIdAndDateWithFund(eq(fundId), any())).thenReturn(Optional.empty());
        when(reconciliationService.reconcileFund(eq("TTE"), any()))
                .thenReturn(ReconciliationDto.builder().fundCode("TTE").isVerified(true).build());

        startupCatchupService.runSingleFundRestoreCatchup("tte");

        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("TTE", LocalDate.of(2026, 10, 16));
        verify(returnCalc).calculateAndSave("TTE");
        verify(publisher).publishEvent(new FundStateChangedEvent("TTE", "RESTORE_CATCHUP_COMPLETED"));
        verify(reconciliationService).reconcileFund("TTE", LocalDate.of(2026, 10, 15));
    }

    @Test
    @DisplayName("Geri Yükleme Telafisi: İlk adımda KAP hata verse bile Drift, Anlık Tahmin ve TEFAS adımları devam etmeli")
    void testRunSingleFundRestoreCatchup_KapFailureDoesNotBlockSubsequentSteps() {
        ReturnCalculationService returnCalc = mock(ReturnCalculationService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ReflectionTestUtils.setField(startupCatchupService, "returnCalculationService", returnCalc);
        ReflectionTestUtils.setField(startupCatchupService, "eventPublisher", publisher);

        when(fundRepository.findActiveByCode("TTE")).thenReturn(Optional.of(sampleFund));
        when(fundReportRepository.existsByFundIdAndStatusAndReportDateBetween(any(), any(), any(), any()))
                .thenThrow(new RuntimeException("KAP erişilemedi"));
        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(any())).thenReturn(false);
        when(reconciliationResultRepository.findLatestVerifiedDateByFundId(fundId))
                .thenReturn(Optional.of(LocalDate.of(2026, 10, 15)));

        startupCatchupService.runSingleFundRestoreCatchup("TTE");

        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("TTE", LocalDate.of(2026, 10, 16));
        verify(returnCalc).calculateAndSave("TTE");
        verify(publisher).publishEvent(new FundStateChangedEvent("TTE", "RESTORE_CATCHUP_COMPLETED"));
    }

    @Test
    @DisplayName("Geri Yükleme Telafisi: Aktif olmayan fon sessizce atlanmalı")
    void testRunSingleFundRestoreCatchup_InactiveFundSkipped() {
        when(fundRepository.findActiveByCode("TTE")).thenReturn(Optional.empty());

        startupCatchupService.runSingleFundRestoreCatchup("TTE");

        verifyNoInteractions(weightDriftService, reconciliationService);
    }

    @Test
    @DisplayName("Sabah Ağırlık Kayması: Kısmi hata durumunda gün mühürlenmemeli ve DB'de kalibre olan fon atlanmalı")
    void testCatchupMorningWeightDrift_PartialFailureDoesNotSealAndSkipsAlreadyCalibrated() {
        DailyHoldingDriftRepository driftRepo = mock(DailyHoldingDriftRepository.class);
        FundSnapshotRepository snapshotRepo = mock(FundSnapshotRepository.class);
        ReflectionTestUtils.setField(startupCatchupService, "dailyHoldingDriftRepository", driftRepo);
        ReflectionTestUtils.setField(startupCatchupService, "fundSnapshotRepository", snapshotRepo);

        LocalDate today = LocalDate.of(2026, 10, 16);
        Fund fundOk = Fund.builder().id(UUID.randomUUID()).code("KHA").title("KHA").isActive(true).build();
        Fund fundFail = Fund.builder().id(UUID.randomUUID()).code("ICZ").title("ICZ").isActive(true).build();
        FundSnapshot snapTte = FundSnapshot.builder().id(UUID.randomUUID()).fund(sampleFund).snapshotDate(LocalDate.of(2026, 9, 30)).build();
        FundSnapshot snapKha = FundSnapshot.builder().id(UUID.randomUUID()).fund(fundOk).snapshotDate(LocalDate.of(2026, 9, 30)).build();
        FundSnapshot snapIcz = FundSnapshot.builder().id(UUID.randomUUID()).fund(fundFail).snapshotDate(LocalDate.of(2026, 9, 30)).build();

        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(today)).thenReturn(false);
        when(weightDriftExecutionTracker.isCalibratedForDate(today)).thenReturn(false);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund, fundOk, fundFail));
        when(snapshotRepo.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of(snapTte, snapKha, snapIcz));
        when(driftRepo.existsBySnapshotIdAndDriftDate(snapTte.getId(), today)).thenReturn(true);
        when(driftRepo.existsBySnapshotIdAndDriftDate(snapKha.getId(), today)).thenReturn(false);
        when(driftRepo.existsBySnapshotIdAndDriftDate(snapIcz.getId(), today)).thenReturn(false);
        when(weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot("KHA", today))
                .thenReturn(List.of(DriftedHoldingDto.builder().ticker("BIMAS").build()));
        when(weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot("ICZ", today))
                .thenThrow(new RuntimeException("Geçici fiyat hatası"));

        startupCatchupService.catchupMorningWeightDriftIfMissed();

        verify(weightDriftService, never()).calibrateAndSaveDriftForLatestFundSnapshot("TTE", today);
        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("KHA", today);
        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("ICZ", today);
        verify(weightDriftExecutionTracker, never()).markCalibrated(today);
    }

    @Test
    @DisplayName("Açılış Tahmin Yenileme: Bayat tahmin yenilenmeli, bugünkü güncel tahmin ve snapshot'sız fon atlanmalı")
    void testCatchupStaleEstimates_RefreshesOnlyStaleWithSnapshot() {
        ReturnCalculationService returnCalc = mock(ReturnCalculationService.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        FundSnapshotRepository snapshotRepo = mock(FundSnapshotRepository.class);
        EstimateRunRepository runRepo = mock(EstimateRunRepository.class);
        ReflectionTestUtils.setField(startupCatchupService, "returnCalculationService", returnCalc);
        ReflectionTestUtils.setField(startupCatchupService, "eventPublisher", publisher);
        ReflectionTestUtils.setField(startupCatchupService, "fundSnapshotRepository", snapshotRepo);
        ReflectionTestUtils.setField(startupCatchupService, "estimateRunRepository", runRepo);

        Fund freshFund = Fund.builder().id(UUID.randomUUID()).code("KHA").title("KHA").isActive(true).build();
        Fund noSnapFund = Fund.builder().id(UUID.randomUUID()).code("ICZ").title("ICZ").isActive(true).build();

        FundSnapshot snapStale = FundSnapshot.builder().id(UUID.randomUUID()).fund(sampleFund).snapshotDate(LocalDate.of(2026, 9, 30)).build();
        FundSnapshot snapFresh = FundSnapshot.builder().id(UUID.randomUUID()).fund(freshFund).snapshotDate(LocalDate.of(2026, 9, 30)).build();

        EstimateRun staleRun = EstimateRun.builder()
                .id(UUID.randomUUID())
                .fund(sampleFund)
                .snapshot(snapStale)
                .calculatedAt(LocalDateTime.of(2026, 10, 14, 16, 0))
                .build();
        EstimateRun freshRun = EstimateRun.builder()
                .id(UUID.randomUUID())
                .fund(freshFund)
                .snapshot(snapFresh)
                .calculatedAt(LocalDateTime.of(2026, 10, 16, 10, 15))
                .build();

        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(sampleFund, freshFund, noSnapFund));
        when(snapshotRepo.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of(snapStale, snapFresh));
        when(runRepo.findLatestEstimateRunsForActiveFunds()).thenReturn(List.of(staleRun, freshRun));

        startupCatchupService.catchupStaleEstimatesIfNeeded();

        verify(returnCalc).calculateAndSave("TTE");
        verify(publisher).publishEvent(new FundStateChangedEvent("TTE", "STARTUP_ESTIMATE_REFRESHED"));
        verify(returnCalc, never()).calculateAndSave("KHA");
        verify(returnCalc, never()).calculateAndSave("ICZ");
    }
}
