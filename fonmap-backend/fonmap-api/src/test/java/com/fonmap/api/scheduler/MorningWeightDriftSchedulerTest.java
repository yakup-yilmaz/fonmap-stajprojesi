package com.fonmap.api.scheduler;

import com.fonmap.application.service.drift.WeightDriftExecutionTracker;
import com.fonmap.application.service.drift.WeightDriftService;
import com.fonmap.application.service.drift.dto.DriftedHoldingDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MorningWeightDriftSchedulerTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Mock
    private FundRepository fundRepository;

    @Mock
    private WeightDriftService weightDriftService;

    @Mock
    private MarketHolidayRepository marketHolidayRepository;

    @Mock
    private WeightDriftExecutionTracker weightDriftExecutionTracker;

    @Mock
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;

    @Mock
    private FundSnapshotRepository fundSnapshotRepository;

    private MorningWeightDriftScheduler scheduler;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-10-16T06:50:00Z"), ISTANBUL); // 09:50 TRT
        today = LocalDate.of(2026, 10, 16);
        scheduler = new MorningWeightDriftScheduler(
                fundRepository,
                weightDriftService,
                marketHolidayRepository,
                weightDriftExecutionTracker,
                clock
        );
        ReflectionTestUtils.setField(scheduler, "dailyHoldingDriftRepository", dailyHoldingDriftRepository);
        ReflectionTestUtils.setField(scheduler, "fundSnapshotRepository", fundSnapshotRepository);
    }

    @Test
    @DisplayName("Kısmi hata durumunda gün mühürlenmemeli, DB'de kalibre olan fon atlanmalı")
    void shouldNotSealDayWhenAnyFundFailsAndSkipAlreadyCalibrated() {
        Fund f1 = Fund.builder().id(UUID.randomUUID()).code("TTE").isActive(true).build();
        Fund f2 = Fund.builder().id(UUID.randomUUID()).code("KHA").isActive(true).build();
        FundSnapshot s1 = FundSnapshot.builder().id(UUID.randomUUID()).fund(f1).snapshotDate(LocalDate.of(2026, 9, 30)).build();
        FundSnapshot s2 = FundSnapshot.builder().id(UUID.randomUUID()).fund(f2).snapshotDate(LocalDate.of(2026, 9, 30)).build();

        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(today)).thenReturn(false);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(f1, f2));
        when(fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of(s1, s2));
        when(dailyHoldingDriftRepository.existsBySnapshotIdAndDriftDate(s1.getId(), today)).thenReturn(true);
        when(dailyHoldingDriftRepository.existsBySnapshotIdAndDriftDate(s2.getId(), today)).thenReturn(false);
        when(weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot("KHA", today))
                .thenThrow(new RuntimeException("Fiyat kaynağı hatası"));

        scheduler.runMorningWeightDrift();

        verify(weightDriftService, never()).calibrateAndSaveDriftForLatestFundSnapshot("TTE", today);
        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("KHA", today);
        verify(weightDriftExecutionTracker, never()).markCalibrated(today);
    }

    @Test
    @DisplayName("Tüm fonlar başarılı veya önceden kalibre edilmişse gün mühürlenmeli")
    void shouldSealDayWhenAllFundsCalibratedWithoutErrors() {
        Fund f1 = Fund.builder().id(UUID.randomUUID()).code("TTE").isActive(true).build();
        FundSnapshot s1 = FundSnapshot.builder().id(UUID.randomUUID()).fund(f1).snapshotDate(LocalDate.of(2026, 9, 30)).build();

        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(today)).thenReturn(false);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(f1));
        when(fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds()).thenReturn(List.of(s1));
        when(dailyHoldingDriftRepository.existsBySnapshotIdAndDriftDate(s1.getId(), today)).thenReturn(false);
        when(weightDriftService.calibrateAndSaveDriftForLatestFundSnapshot("TTE", today))
                .thenReturn(List.of(DriftedHoldingDto.builder().ticker("ASELS").build()));

        scheduler.runMorningWeightDrift();

        verify(weightDriftService).calibrateAndSaveDriftForLatestFundSnapshot("TTE", today);
        verify(weightDriftExecutionTracker).markCalibrated(today);
    }
}
