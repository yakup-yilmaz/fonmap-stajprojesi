package com.fonmap.application.service.drift;

import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.service.PriceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WeightDriftServiceTest {

    @Mock
    private HoldingRepository holdingRepository;

    @Mock
    private FundSnapshotRepository fundSnapshotRepository;

    @Mock
    private PriceService priceService;

    @InjectMocks
    private WeightDriftService weightDriftService;

    private Instrument thyaoInstrument;
    private Instrument aselsInstrument;
    private Instrument repoInstrument;

    @BeforeEach
    void setUp() {
        thyaoInstrument = Instrument.builder()
                .id(1L)
                .ticker("THYAO")
                .isinCode("TRATHYAO91M5")
                .assetClass(AssetClass.EQUITY)
                .build();

        aselsInstrument = Instrument.builder()
                .id(2L)
                .ticker("ASELS")
                .isinCode("TRAASELS91H2")
                .assetClass(AssetClass.EQUITY)
                .build();

        repoInstrument = Instrument.builder()
                .id(3L)
                .ticker("REPO")
                .assetClass(AssetClass.DEPOSIT)
                .build();
    }

    @Test
    @DisplayName("Formül 4.2: %50-%50 iki hisseden biri %50 artınca ağırlıklar %60-%40 olmalı")
    void shouldCalculateCorrectDriftForTwoEquities() {
        Holding thyaoHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(thyaoInstrument)
                .weightRatio(new BigDecimal("0.5000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        Holding aselsHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(aselsInstrument)
                .weightRatio(new BigDecimal("0.5000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        Map<String, MarketPriceDto> priceMap = Map.of(
                "THYAO", MarketPriceDto.builder().symbol("THYAO").currentPrice(new BigDecimal("155.00"))
                        .previousClose(new BigDecimal("150.00")).build(),
                "ASELS", MarketPriceDto.builder().symbol("ASELS").currentPrice(new BigDecimal("101.00"))
                        .previousClose(new BigDecimal("100.00")).build()
        );
        when(priceService.getPrices(anyList())).thenReturn(priceMap);

        List<DriftedHoldingDto> results = weightDriftService.calculateDrift(List.of(thyaoHolding, aselsHolding));

        DriftedHoldingDto thyaoDto = results.stream().filter(d -> d.getTicker().equals("THYAO")).findFirst().orElseThrow();
        DriftedHoldingDto aselsDto = results.stream().filter(d -> d.getTicker().equals("ASELS")).findFirst().orElseThrow();

        assertThat(thyaoDto.getGrowthFactor()).isEqualByComparingTo("1.500000");
        assertThat(aselsDto.getGrowthFactor()).isEqualByComparingTo("1.000000");
        assertThat(thyaoDto.getEffectiveWeight()).isEqualByComparingTo("0.600000");
        assertThat(aselsDto.getEffectiveWeight()).isEqualByComparingTo("0.400000");
        assertThat(thyaoDto.getEffectiveWeight().add(aselsDto.getEffectiveWeight())).isEqualByComparingTo("1.000000");
    }

    @Test
    @DisplayName("Repo ve tahvil gibi sabit getirili varlıklarda growthFactor=1.0 korunmalı ve fiyat servisine sorulmamalı")
    void shouldKeepGrowthFactorOneForDepositAndBondEvenIfRatePresent() {
        Instrument bondInstrument = Instrument.builder()
                .id(4L)
                .ticker("TRT120826T16")
                .title("Devlet Tahvili")
                .assetClass(AssetClass.BOND)
                .build();

        Holding thyaoHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(thyaoInstrument)
                .weightRatio(new BigDecimal("0.5000"))
                .reportPrice(new BigDecimal("200.00"))
                .isShort(false)
                .build();

        Holding repoHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(repoInstrument)
                .weightRatio(new BigDecimal("0.3000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        Holding bondHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(bondInstrument)
                .weightRatio(new BigDecimal("0.2000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        Map<String, BigDecimal> prevCloses = Map.of(
                "THYAO", new BigDecimal("200.00"),
                "REPO", new BigDecimal("0.37"),
                "TRT120826T16", new BigDecimal("0.37")
        );

        List<DriftedHoldingDto> results = weightDriftService.calculateDriftWithPreviousCloses(
                List.of(thyaoHolding, repoHolding, bondHolding), prevCloses);

        DriftedHoldingDto repoDto = results.stream().filter(d -> d.getTicker().equals("REPO")).findFirst().orElseThrow();
        DriftedHoldingDto bondDto = results.stream().filter(d -> d.getTicker().equals("TRT120826T16")).findFirst().orElseThrow();

        assertThat(repoDto.getGrowthFactor()).isEqualByComparingTo("1.000000");
        assertThat(repoDto.getEffectiveWeight()).isEqualByComparingTo("0.300000");
        assertThat(bondDto.getGrowthFactor()).isEqualByComparingTo("1.000000");
        assertThat(bondDto.getEffectiveWeight()).isEqualByComparingTo("0.200000");
    }

    @Test
    @DisplayName("Short Pozisyon NAV Matematiği: Hisse %20 artarsa NAV %4 düşer ve short notional/NAV ağırlığı %25'e yükselir")
    void shouldHandleShortPositionsWithTrueNavScaling() {
        Holding shortHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(thyaoInstrument)
                .weightRatio(new BigDecimal("0.2000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(true)
                .build();

        Holding cashHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(repoInstrument)
                .weightRatio(new BigDecimal("0.8000"))
                .reportPrice(null)
                .isShort(false)
                .build();

        when(priceService.getPrices(List.of("THYAO"))).thenReturn(Map.of(
                "THYAO", MarketPriceDto.builder().symbol("THYAO").previousClose(new BigDecimal("120.00")).build()
        ));

        List<DriftedHoldingDto> results = weightDriftService.calculateDrift(List.of(shortHolding, cashHolding));

        DriftedHoldingDto shortDto = results.stream().filter(d -> d.getTicker().equals("THYAO")).findFirst().orElseThrow();
        DriftedHoldingDto cashDto = results.stream().filter(d -> d.getTicker().equals("REPO")).findFirst().orElseThrow();

        // NAV_ratio = 1 + 0 - 0.20*(1.20 - 1) = 0.96
        // short effectiveWeight = 0.20 * 1.20 / 0.96 = 0.250000
        // cash effectiveWeight = 0.80 * 1.00 / 0.96 = 0.833333
        assertThat(shortDto.getGrowthFactor()).isEqualByComparingTo("1.200000");
        assertThat(shortDto.getEffectiveWeight()).isEqualByComparingTo("0.250000");
        assertThat(cashDto.getEffectiveWeight()).isEqualByComparingTo("0.833333");
    }

    @Test
    @DisplayName("Kaldıraçlı ve Serbest Fon: Sürekli NAV ölçeklemesi (%90-%110 eşiği olmadan) doğru ağırlık üretmeli")
    void shouldScaleLeveragedFundSmoothlyByNav() {
        Holding repoHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(repoInstrument)
                .weightRatio(new BigDecimal("0.9000"))
                .isShort(false)
                .build();

        Holding cashHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(Instrument.builder().ticker("TEMINAT").assetClass(AssetClass.DEPOSIT).build())
                .weightRatio(new BigDecimal("0.1000"))
                .isShort(false)
                .build();

        Holding viopHolding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(Instrument.builder().ticker("F_THYAO1026").assetClass(AssetClass.VIOP).build())
                .weightRatio(new BigDecimal("0.4000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        when(priceService.getPrices(List.of("THYAO"))).thenReturn(Map.of(
                "THYAO", MarketPriceDto.builder().symbol("THYAO").previousClose(new BigDecimal("150.00")).build()
        ));

        List<DriftedHoldingDto> results = weightDriftService.calculateDrift(List.of(repoHolding, cashHolding, viopHolding));

        DriftedHoldingDto viopDto = results.stream().filter(d -> d.getTicker().equals("F_THYAO1026")).findFirst().orElseThrow();
        DriftedHoldingDto repoDto = results.stream().filter(d -> d.getTicker().equals("REPO")).findFirst().orElseThrow();
        DriftedHoldingDto cashDto = results.stream().filter(d -> d.getTicker().equals("TEMINAT")).findFirst().orElseThrow();

        // NAV_ratio = 1 + 0.40 * (1.50 - 1) = 1.20
        assertThat(viopDto.getGrowthFactor()).isEqualByComparingTo("1.500000");
        assertThat(viopDto.getEffectiveWeight()).isEqualByComparingTo("0.500000");
        assertThat(repoDto.getEffectiveWeight()).isEqualByComparingTo("0.750000");
        assertThat(cashDto.getEffectiveWeight()).isEqualByComparingTo("0.083333");
    }

    @Test
    @DisplayName("VİOP 100x kontrat değeri ile spot fiyat ölçeği uyuşmadığında ağırlık çökmeden 1.00 korunmalı")
    void shouldProtectViopWeightFromContractMultiplierMismatch() {
        Holding viopContract = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(Instrument.builder().ticker("F_THYAO1026").assetClass(AssetClass.VIOP).build())
                .weightRatio(new BigDecimal("0.3000"))
                .reportPrice(new BigDecimal("30000.00"))
                .isShort(false)
                .build();

        when(priceService.getPrices(List.of("THYAO"))).thenReturn(Map.of(
                "THYAO", MarketPriceDto.builder().symbol("THYAO").previousClose(new BigDecimal("300.00")).build()
        ));

        List<DriftedHoldingDto> results = weightDriftService.calculateDrift(List.of(viopContract));
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getGrowthFactor()).isEqualByComparingTo("1.000000");
        assertThat(results.get(0).getEffectiveWeight()).isEqualByComparingTo("0.300000");
    }

    @Test
    @DisplayName("Fund Snapshot Delegasyon Testi: En güncel snapshot holdingleri drift ettirilmeli")
    void shouldCalculateDriftForLatestFundSnapshot() {
        UUID snapshotId = UUID.randomUUID();
        Fund fund = Fund.builder().code("THF").build();
        FundSnapshot snapshot = FundSnapshot.builder().id(snapshotId).fund(fund).snapshotDate(LocalDate.now()).build();

        Holding holding = Holding.builder()
                .id(UUID.randomUUID())
                .instrument(thyaoInstrument)
                .weightRatio(new BigDecimal("1.0000"))
                .reportPrice(new BigDecimal("100.00"))
                .isShort(false)
                .build();

        when(fundSnapshotRepository.findLatestByFundCode(eq("THF"), any(PageRequest.class))).thenReturn(List.of(snapshot));
        when(holdingRepository.findBySnapshotIdWithInstrument(snapshotId)).thenReturn(List.of(holding));
        when(priceService.getPrices(anyList())).thenReturn(Map.of(
                "THYAO", MarketPriceDto.builder().symbol("THYAO").previousClose(new BigDecimal("100.00")).build()
        ));

        List<DriftedHoldingDto> results = weightDriftService.calculateDriftForLatestFundSnapshot("THF");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getEffectiveWeight()).isEqualByComparingTo("1.000000");
    }
}
