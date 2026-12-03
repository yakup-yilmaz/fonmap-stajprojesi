package com.fonmap.api.controller;

import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.domain.entity.EstimateDetail;
import com.fonmap.domain.entity.EstimateRun;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.domain.enums.ConfidenceLevel;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EstimateControllerTest {

    @Mock
    private FundRepository fundRepository;
    @Mock
    private EstimateRunRepository estimateRunRepository;
    @Mock
    private ReturnCalculationService returnCalculationService;
    @Mock
    private FundSnapshotRepository fundSnapshotRepository;
    @Mock
    private EstimateDetailRepository estimateDetailRepository;
    @Mock
    private TefasClient tefasClient;

    @InjectMocks
    private EstimateController estimateController;

    @BeforeEach
    void setUp() {
        estimateController.invalidateCache();
    }

    @Test
    @DisplayName("GET /estimates/latest - N+1 olmadan toplu snapshot ve toplu estimate sorgusu kullanmalı")
    void getLatestEstimates_UsesBatchQueriesWithoutNPlusOne() {
        Fund tte = Fund.builder().id(UUID.randomUUID()).code("TTE").title("Teknoloji").manager("İş Portföy").build();
        EstimateRun run = EstimateRun.builder().id(UUID.randomUUID()).fund(tte)
                .estimatedReturn(new BigDecimal("0.015000")).coverageRatio(new BigDecimal("0.9500"))
                .confidenceLevel(ConfidenceLevel.HIGH).calculatedAt(LocalDateTime.now()).build();

        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(tte));
        when(fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of());
        when(estimateRunRepository.findLatestEstimateRunsForActiveFunds()).thenReturn(List.of(run));
        when(tefasClient.fetchLatestFundPrice("TTE")).thenReturn(Optional.empty());

        ResponseEntity<List<EstimateController.LiveFundCardResponse>> res = estimateController.getLatestEstimates(false);

        assertThat(res.getBody()).hasSize(1);
        assertThat(res.getBody().get(0).fundCode()).isEqualTo("TTE");
        verify(fundSnapshotRepository, times(1)).findLatestSnapshotsForAllActiveFunds();
        verify(estimateRunRepository, times(1)).findLatestEstimateRunsForActiveFunds();
        verify(estimateRunRepository, never()).findLatestByFundCode(anyString(), any());
    }

    @Test
    @DisplayName("GET /estimates/{code} - Fast-path null estimatedReturn ile NPE atmamalı, gerçek isShort ve assetClass dönmeli")
    void getEstimateForFund_FastPath_NullSafeAndPreservesShortAndAssetClass() {
        Fund fund = Fund.builder().id(UUID.randomUUID()).code("TTE").title("Teknoloji").manager("İş Portföy")
                .annualFeeRatio(new BigDecimal("0.0252")).build();
        UUID runId = UUID.randomUUID();
        EstimateRun run = EstimateRun.builder().id(runId).fund(fund)
                .estimatedReturn(null)
                .coverageRatio(new BigDecimal("0.9000"))
                .confidenceLevel(ConfidenceLevel.HIGH)
                .calculatedAt(LocalDateTime.now())
                .build();

        Instrument viop = Instrument.builder().id(10L).ticker("F_XU0301226").title("VİOP Endeks")
                .assetClass(AssetClass.VIOP).build();
        EstimateDetail shortDetail = EstimateDetail.builder()
                .instrument(viop)
                .effectiveWeight(new BigDecimal("0.150000"))
                .assetReturn(new BigDecimal("0.010000"))
                .weightedContribution(new BigDecimal("-0.001500"))
                .isShort(true)
                .build();

        when(fundRepository.findActiveByCode("TTE")).thenReturn(Optional.of(fund));
        when(fundSnapshotRepository.findLatestByFundCode(eq("TTE"), any())).thenReturn(List.of());
        when(estimateRunRepository.findLatestByFundCode(eq("TTE"), any())).thenReturn(List.of(run));
        when(estimateDetailRepository.findByEstimateRunIdWithInstrument(runId)).thenReturn(List.of(shortDetail));
        when(tefasClient.fetchLatestFundPrice("TTE")).thenReturn(Optional.empty());

        ResponseEntity<EstimateController.FundEstimateDetailResponse> res = estimateController.getEstimateForFund("TTE", false);

        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().estimatedReturn()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(res.getBody().allHoldings()).hasSize(1);
        EstimateController.ContributorItem item = res.getBody().allHoldings().get(0);
        assertThat(item.isShort()).isTrue();
        assertThat(item.assetClass()).isEqualTo("VIOP");
    }

    @Test
    @DisplayName("GET /estimates/latest?force=true hata alırsa calculateAndSave aynı fon için ikinci kez çağrılmamalı")
    void getLatestEstimates_ForceFailure_DoesNotInvokeCalculateTwice() {
        Fund tte = Fund.builder().id(UUID.randomUUID()).code("TTE").title("Teknoloji").manager("İş Portföy").build();
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(tte));
        when(fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of());
        when(returnCalculationService.calculateAndSave("TTE")).thenThrow(new IllegalStateException("No snapshot"));

        ResponseEntity<List<EstimateController.LiveFundCardResponse>> res = estimateController.getLatestEstimates(true);

        assertThat(res.getBody()).isEmpty();
        verify(returnCalculationService, times(1)).calculateAndSave("TTE");
    }
}
