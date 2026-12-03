package com.fonmap.application.service.backtest;

import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import com.fonmap.application.service.backtest.dto.BatchBacktestResultDto;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.client.HistoricalPriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundDto;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.service.PriceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BacktestServiceTest {

    @Mock
    private FundRepository fundRepository;

    @Mock
    private FundSnapshotRepository fundSnapshotRepository;

    @Mock
    private HoldingRepository holdingRepository;

    @Mock
    private TefasClient tefasClient;

    @Mock
    private PriceService priceService;

    @Mock
    private WeightDriftService weightDriftService;

    private BacktestService backtestService;

    private Fund fund;
    private Instrument thyaoInstrument;

    @BeforeEach
    void setUp() {
        backtestService = new BacktestService(
                fundRepository,
                fundSnapshotRepository,
                holdingRepository,
                tefasClient,
                priceService,
                weightDriftService);

        fund = Fund.builder()
                .id(UUID.randomUUID())
                .code("THF")
                .title("Tera Portföy Hisse Senedi Fonu")
                .annualFeeRatio(new BigDecimal("0.0200"))
                .build();

        thyaoInstrument = Instrument.builder()
                .id(1L)
                .ticker("THYAO")
                .title("Türk Hava Yolları")
                .assetClass(AssetClass.EQUITY)
                .build();
    }

    @Test
    @DisplayName("Point-in-Time Çoklu Snapshot Testi: 31 Temmuz ve 31 Ağustos snapshotları doğru tarihlerde seçilmeli")
    void shouldSelectCorrectPointInTimeSnapshotAcrossMonths() {
        LocalDate julyReportDate = LocalDate.of(2026, 7, 31);
        LocalDate augustReportDate = LocalDate.of(2026, 8, 31);

        FundSnapshot julySnapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(julyReportDate).build();
        FundSnapshot augustSnapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(augustReportDate).build();

        Holding holdingJuly = Holding.builder().id(UUID.randomUUID()).snapshot(julySnapshot)
                .instrument(thyaoInstrument).weightRatio(new BigDecimal("1.0000")).build();
        Holding holdingAugust = Holding.builder().id(UUID.randomUUID()).snapshot(augustSnapshot)
                .instrument(thyaoInstrument).weightRatio(new BigDecimal("1.0000")).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));

        LocalDate date1 = LocalDate.of(2026, 8, 10);
        LocalDate date2 = LocalDate.of(2026, 8, 11);
        LocalDate date3 = LocalDate.of(2026, 9, 5);

        List<TefasFundDto> tefasList = List.of(
                TefasFundDto.builder().fundCode("THF").priceDate(date1).unitPrice(new BigDecimal("10.000000")).build(),
                TefasFundDto.builder().fundCode("THF").priceDate(date2).unitPrice(new BigDecimal("10.100000")).build(),
                TefasFundDto.builder().fundCode("THF").priceDate(date3).unitPrice(new BigDecimal("10.302000")).build()
        );
        when(tefasClient.fetchHistoricalPrices(eq("THF"), any(), any())).thenReturn(new ArrayList<>(tefasList));

        when(fundSnapshotRepository.findLatestByFundCodeAndDateBefore(eq("THF"), eq(date2), any(Pageable.class)))
                .thenReturn(List.of(julySnapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(julySnapshot.getId())).thenReturn(List.of(holdingJuly));

        when(fundSnapshotRepository.findLatestByFundCodeAndDateBefore(eq("THF"), eq(date3), any(Pageable.class)))
                .thenReturn(List.of(augustSnapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(augustSnapshot.getId())).thenReturn(List.of(holdingAugust));

        Map<LocalDate, Map<String, MarketPriceDto>> priceOverride = new HashMap<>();
        priceOverride.put(date2, Map.of("THYAO", MarketPriceDto.builder().symbol("THYAO")
                .dailyChangeRatio(new BigDecimal("0.010079")).build()));
        priceOverride.put(date3, Map.of("THYAO", MarketPriceDto.builder().symbol("THYAO")
                .dailyChangeRatio(new BigDecimal("0.020079")).build()));

        BacktestReportDto report = backtestService.runBacktest("THF", date1, date3, priceOverride);

        assertThat(report).isNotNull();
        assertThat(report.getTotalDaysTested()).isEqualTo(2);
        assertThat(report.getDailyRecords().get(0).getSnapshotDateUsed()).isEqualTo(julyReportDate);
        assertThat(report.getDailyRecords().get(1).getSnapshotDateUsed()).isEqualTo(augustReportDate);
        assertThat(report.getDirectionalAccuracy()).isEqualByComparingTo("1.0000");
        assertThat(report.getSuccessRate()).isEqualByComparingTo("1.0000");
        verifyNoInteractions(priceService);
    }

    @Test
    @DisplayName("Metrik ve İstatistik Doğrulama: Küçük hatalarda bile MAE ve RMSE sıfırlanmadan doğru hesaplanmalı")
    void shouldCalculateMetricsCorrectlyIncludingSmallRmse() {
        LocalDate date1 = LocalDate.of(2026, 9, 1);
        LocalDate date2 = LocalDate.of(2026, 9, 2);
        LocalDate date3 = LocalDate.of(2026, 9, 3);

        FundSnapshot snapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(date1).build();
        Holding holding = Holding.builder().id(UUID.randomUUID()).snapshot(snapshot)
                .instrument(thyaoInstrument).weightRatio(BigDecimal.ONE).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(tefasClient.fetchHistoricalPrices(any(), any(), any())).thenReturn(new ArrayList<>(List.of(
                TefasFundDto.builder().priceDate(date1).unitPrice(new BigDecimal("10.00")).build(),
                TefasFundDto.builder().priceDate(date2).unitPrice(new BigDecimal("10.10")).build(),
                TefasFundDto.builder().priceDate(date3).unitPrice(new BigDecimal("10.2010")).build()
        )));
        when(fundSnapshotRepository.findLatestByFundCodeAndDateBefore(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(snapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(any())).thenReturn(List.of(holding));

        Map<LocalDate, Map<String, MarketPriceDto>> priceOverride = new HashMap<>();
        priceOverride.put(date2, Map.of("THYAO", MarketPriceDto.builder().dailyChangeRatio(new BigDecimal("0.010455")).build()));
        priceOverride.put(date3, Map.of("THYAO", MarketPriceDto.builder().dailyChangeRatio(new BigDecimal("0.010455")).build()));

        BacktestReportDto report = backtestService.runBacktest("THF", date1, date3, priceOverride);

        assertThat(report.getTotalDaysTested()).isEqualTo(2);
        assertThat(report.getMeanAbsoluteError()).isEqualByComparingTo("0.000400");
        assertThat(report.getRootMeanSquaredError()).isEqualByComparingTo("0.000400");
    }

    @Test
    @DisplayName("Günlük Ağırlık Kayması (Weight Drift): 2. gün %50-%50 yerine %55-%45 ağırlıkla hesaplanmalı")
    void shouldTrackDailyWeightDriftAccurately() {
        LocalDate snapDate = LocalDate.of(2026, 8, 31);
        FundSnapshot snapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapDate).build();
        Instrument ereglInstrument = Instrument.builder().id(2L).ticker("EREGL").assetClass(AssetClass.EQUITY).build();

        Holding hThyao = Holding.builder().id(UUID.randomUUID()).snapshot(snapshot)
                .instrument(thyaoInstrument).weightRatio(new BigDecimal("0.5000")).build();
        Holding hEregl = Holding.builder().id(UUID.randomUUID()).snapshot(snapshot)
                .instrument(ereglInstrument).weightRatio(new BigDecimal("0.5000")).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findLatestByFundCodeAndDateBefore(eq("THF"), any(), any())).thenReturn(List.of(snapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId())).thenReturn(List.of(hThyao, hEregl));

        LocalDate d0 = LocalDate.of(2026, 9, 1);
        LocalDate d1 = LocalDate.of(2026, 9, 2);
        LocalDate d2 = LocalDate.of(2026, 9, 3);

        when(tefasClient.fetchHistoricalPrices(any(), any(), any())).thenReturn(new ArrayList<>(List.of(
                TefasFundDto.builder().priceDate(d0).unitPrice(new BigDecimal("100.00")).build(),
                TefasFundDto.builder().priceDate(d1).unitPrice(new BigDecimal("100.00")).build(),
                TefasFundDto.builder().priceDate(d2).unitPrice(new BigDecimal("102.75")).build()
        )));

        Map<LocalDate, Map<String, MarketPriceDto>> priceOverride = new HashMap<>();
        priceOverride.put(d1, Map.of(
                "THYAO", MarketPriceDto.builder().dailyChangeRatio(new BigDecimal("0.1000")).build(),
                "EREGL", MarketPriceDto.builder().dailyChangeRatio(new BigDecimal("-0.1000")).build()
        ));
        priceOverride.put(d2, Map.of(
                "THYAO", MarketPriceDto.builder().dailyChangeRatio(new BigDecimal("0.0500")).build(),
                "EREGL", MarketPriceDto.builder().dailyChangeRatio(BigDecimal.ZERO).build()
        ));

        BacktestReportDto report = backtestService.runBacktest("THF", d0, d2, priceOverride);

        assertThat(report.getTotalDaysTested()).isEqualTo(2);
        BacktestReportDto.DailyBacktestRecord day2Record = report.getDailyRecords().get(1);
        assertThat(day2Record.getEstimatedReturn()).isGreaterThan(new BigDecimal("0.0260"));
        assertThat(day2Record.getToleranceStatus()).isEqualTo("KUSURSUZ 🟢");
        assertThat(day2Record.getCumulativeActualReturn()).isEqualByComparingTo(new BigDecimal("0.027500"));
    }

    @Test
    @DisplayName("Repo/Para Piyasası varlığı backtest'te %0 yerine merkezi politika faizi * takvimGünü / 365 üretmeli")
    void shouldAccruePolicyRateForRepoHoldingsInBacktest() {
        LocalDate snapDate = LocalDate.of(2026, 8, 31);
        FundSnapshot snapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapDate).build();
        Instrument repo = Instrument.builder().id(3L).ticker("REPO").title("Ters Repo").assetClass(AssetClass.DEPOSIT).build();
        Holding hRepo = Holding.builder().id(UUID.randomUUID()).snapshot(snapshot).instrument(repo)
                .weightRatio(BigDecimal.ONE).build();

        LocalDate fri = LocalDate.of(2026, 9, 4);
        LocalDate mon = LocalDate.of(2026, 9, 7); // 3 calendar days

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findLatestByFundCodeAndDateBefore(eq("THF"), eq(mon), any())).thenReturn(List.of(snapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId())).thenReturn(List.of(hRepo));
        when(tefasClient.fetchHistoricalPrices(any(), any(), any())).thenReturn(new ArrayList<>(List.of(
                TefasFundDto.builder().priceDate(fri).unitPrice(new BigDecimal("100.00")).build(),
                TefasFundDto.builder().priceDate(mon).unitPrice(new BigDecimal("100.2877")).build()
        )));

        BacktestReportDto report = backtestService.runBacktest("THF", mon, mon, Collections.emptyMap());

        // 0.37 * 3 / 365 = 0.003041, fee = 0.02 * 3 / 365 = 0.000164 -> net = 0.002877
        assertThat(report.getTotalDaysTested()).isEqualTo(1);
        assertThat(report.getDailyRecords().get(0).getEstimatedReturn()).isEqualByComparingTo("0.002877");
        assertThat(report.getDailyRecords().get(0).getCoverageRatio()).isEqualByComparingTo("1.0000");
    }

    @Test
    @DisplayName("Zincir Bütünlüğü Kalkanı: En güncel rapor eski kalmışsa simülasyon güvenli sınırda durdurulmalı")
    void shouldClampSimulationEndDateWhenLatestSnapshotIsStale() {
        LocalDate snapDate = LocalDate.of(2026, 8, 31);
        FundSnapshot staleSnapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapDate).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findAllByFundCodeOrderByDateDesc("THF")).thenReturn(List.of(staleSnapshot));

        LocalDate requestedEnd = LocalDate.of(2026, 10, 15);
        LocalDate clampedEnd = snapDate.plusMonths(1);

        TefasFundDto tefasD0 = TefasFundDto.builder().fundCode("THF").priceDate(LocalDate.of(2026, 9, 1))
                .unitPrice(new BigDecimal("10.0")).build();
        TefasFundDto tefasD1 = TefasFundDto.builder().fundCode("THF").priceDate(clampedEnd)
                .unitPrice(new BigDecimal("10.5")).build();
        when(tefasClient.fetchHistoricalPrices(eq("THF"), eq(LocalDate.of(2026, 9, 1).minusDays(15)), eq(clampedEnd)))
                .thenReturn(new ArrayList<>(List.of(tefasD0, tefasD1)));

        when(holdingRepository.findBySnapshotIdWithInstrument(any())).thenReturn(Collections.emptyList());

        BacktestReportDto report = backtestService.runBacktest("THF", LocalDate.of(2026, 9, 1), requestedEnd,
                Collections.emptyMap());

        assertThat(report.getChainStatus()).isEqualTo(BacktestReportDto.ChainIntegrityStatus.MISSING_LATEST_SNAPSHOT);
        assertThat(report.isRequiresNewerSnapshot()).isTrue();
        assertThat(report.getEndDate()).isEqualTo(clampedEnd);
        assertThat(report.getIntegrityWarningMessage()).contains("Sistemdeki en güncel rapor '2026-08-31' tarihlidir");
    }

    @Test
    @DisplayName("Zincir Bütünlüğü Kalkanı: İki snapshot arasında atlanmış ay varsa INTERMEDIATE_GAP_DETECTED dönmeli")
    void shouldDetectIntermediateGapBetweenSnapshots() {
        LocalDate snapJuly = LocalDate.of(2026, 7, 31);
        LocalDate snapSep = LocalDate.of(2026, 9, 30);

        FundSnapshot s1 = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapJuly).build();
        FundSnapshot s2 = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapSep).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findAllByFundCodeOrderByDateDesc("THF")).thenReturn(List.of(s2, s1));

        LocalDate d0 = LocalDate.of(2026, 8, 1);
        LocalDate d1 = LocalDate.of(2026, 8, 2);

        when(tefasClient.fetchHistoricalPrices(eq("THF"), any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(new ArrayList<>(List.of(
                        TefasFundDto.builder().fundCode("THF").priceDate(d0).unitPrice(new BigDecimal("10.0")).build(),
                        TefasFundDto.builder().fundCode("THF").priceDate(d1).unitPrice(new BigDecimal("10.2")).build()
                )));
        when(holdingRepository.findBySnapshotIdWithInstrument(any())).thenReturn(Collections.emptyList());

        BacktestReportDto report = backtestService.runBacktest("THF", d0, d1, Collections.emptyMap());

        assertThat(report.getChainStatus()).isEqualTo(BacktestReportDto.ChainIntegrityStatus.INTERMEDIATE_GAP_DETECTED);
        assertThat(report.getIntegrityWarningMessage()).contains("Ara dönem raporu eksik");
    }

    @Test
    @DisplayName("Toplu Backtest: Aktif fonlar sırayla simüle edilmeli")
    void shouldRunAllBacktestsSuccessfully() {
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(fund));
        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findAllByFundCodeOrderByDateDesc("THF")).thenReturn(Collections.emptyList());
        when(fundSnapshotRepository.findLatestByFundCode(eq("THF"), any(Pageable.class))).thenReturn(Collections.emptyList());

        BatchBacktestResultDto batchResult = backtestService.runAllBacktests(true);

        assertThat(batchResult).isNotNull();
        assertThat(batchResult.getTotalFunds()).isEqualTo(1);
        assertThat(batchResult.getResults()).hasSize(1);
        assertThat(batchResult.getResults().get(0).getFundCode()).isEqualTo("THF");
    }

    @Test
    @DisplayName("Prefetch ve simülasyon döngüsü aynı snapshot için holdings sorgusunu yalnızca bir kez çalıştırmalı")
    void shouldQueryHoldingsOnlyOncePerSnapshotDuringPrefetchAndSimulation() {
        HistoricalPriceProvider historicalProvider = mock(HistoricalPriceProvider.class);
        ReflectionTestUtils.setField(backtestService, "historicalPriceProvider", historicalProvider);

        LocalDate snapDate = LocalDate.of(2026, 8, 31);
        LocalDate d1 = LocalDate.of(2026, 9, 1);
        LocalDate d2 = LocalDate.of(2026, 9, 2);

        FundSnapshot snapshot = FundSnapshot.builder().id(UUID.randomUUID()).fund(fund).snapshotDate(snapDate).build();
        Holding holding = Holding.builder().id(UUID.randomUUID()).snapshot(snapshot)
                .instrument(thyaoInstrument).weightRatio(BigDecimal.ONE).build();

        when(fundRepository.findByCode("THF")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findAllByFundCodeOrderByDateDesc("THF")).thenReturn(List.of(snapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(snapshot.getId())).thenReturn(List.of(holding));
        when(tefasClient.fetchHistoricalPrices(eq("THF"), any(), any())).thenReturn(new ArrayList<>(List.of(
                TefasFundDto.builder().fundCode("THF").priceDate(d1).unitPrice(new BigDecimal("10.00")).build(),
                TefasFundDto.builder().fundCode("THF").priceDate(d2).unitPrice(new BigDecimal("10.10")).build()
        )));
        when(historicalProvider.getHistoricalClosesBatch(anyList(), any(), any())).thenReturn(Map.of(
                "THYAO", Map.of(d1, new BigDecimal("100.00"), d2, new BigDecimal("101.00"))
        ));

        BacktestReportDto report = backtestService.runBacktest("THF", d1, d2, null);

        assertThat(report.getTotalDaysTested()).isEqualTo(1);
        verify(fundSnapshotRepository, times(1)).findAllByFundCodeOrderByDateDesc("THF");
        verify(holdingRepository, times(1)).findBySnapshotIdWithInstrument(snapshot.getId());
    }
}
