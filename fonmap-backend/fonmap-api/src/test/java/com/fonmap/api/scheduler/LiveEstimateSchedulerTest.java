package com.fonmap.api.scheduler;

import com.fonmap.api.controller.EstimateController;
import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.application.service.calculation.dto.FundEstimateDto;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.MarketHoliday;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.service.PriceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LiveEstimateSchedulerTest {

    private static final ZoneId IST = ZoneId.of("Europe/Istanbul");

    @Mock
    private FundRepository fundRepository;
    @Mock
    private ReturnCalculationService returnCalculationService;
    @Mock
    private MarketHolidayRepository marketHolidayRepository;
    @Mock
    private PriceService priceService;
    @Mock
    private EstimateController estimateController;

    private LiveEstimateScheduler schedulerAt(LocalDateTime istDateTime) {
        Clock fixedClock = Clock.fixed(istDateTime.atZone(IST).toInstant(), IST);
        return new LiveEstimateScheduler(
                fundRepository,
                returnCalculationService,
                marketHolidayRepository,
                priceService,
                estimateController,
                fixedClock
        );
    }

    @Test
    @DisplayName("Tam gün tatilde seans tahmini çalıştırılmamalı")
    void shouldSkipFullHoliday() {
        LocalDate holidayDate = LocalDate.of(2026, 10, 29);
        LiveEstimateScheduler scheduler = schedulerAt(holidayDate.atTime(11, 0));
        when(marketHolidayRepository.findByHolidayDate(holidayDate))
                .thenReturn(Optional.of(MarketHoliday.builder().holidayDate(holidayDate).isHalfDay(false).build()));

        scheduler.runLiveEstimates();

        verifyNoInteractions(priceService, fundRepository, returnCalculationService);
    }

    @Test
    @DisplayName("Yarım gün tatilde 13:10'da çalışmalı, 13:15'te durmalı")
    void shouldRespectHalfDayClosingTime() {
        LocalDate arefe = LocalDate.of(2026, 10, 28);
        MarketHoliday halfDay = MarketHoliday.builder().holidayDate(arefe).isHalfDay(true).build();
        when(marketHolidayRepository.findByHolidayDate(arefe)).thenReturn(Optional.of(halfDay));

        LiveEstimateScheduler afterHalfClose = schedulerAt(arefe.atTime(13, 15));
        afterHalfClose.runLiveEstimates();
        verifyNoInteractions(returnCalculationService);

        LiveEstimateScheduler atHalfClose = schedulerAt(arefe.atTime(13, 10));
        when(priceService.isMarketTradingToday()).thenReturn(true);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(Fund.builder().code("TTE").build()));
        when(returnCalculationService.calculateAndSave("TTE"))
                .thenReturn(FundEstimateDto.builder().fundCode("TTE").estimatedReturn(BigDecimal.ZERO).build());

        atHalfClose.runLiveEstimates();

        verify(returnCalculationService).calculateAndSave("TTE");
        verify(estimateController).invalidateCache();
    }

    @Test
    @DisplayName("Normal işlem gününde 18:10 kapanış tiki çalışmalı, 18:12 pas geçilmeli")
    void shouldRunAt1810ClosingTickAndStopAfter1811() {
        LocalDate tradingDay = LocalDate.of(2026, 11, 24);
        when(marketHolidayRepository.findByHolidayDate(tradingDay)).thenReturn(Optional.empty());

        LiveEstimateScheduler at1810 = schedulerAt(tradingDay.atTime(18, 10));
        when(priceService.isMarketTradingToday()).thenReturn(true);
        when(fundRepository.findAllActiveFundsOrdered()).thenReturn(List.of(Fund.builder().code("TTE").build()));
        when(returnCalculationService.calculateAndSave("TTE"))
                .thenReturn(FundEstimateDto.builder().fundCode("TTE").estimatedReturn(BigDecimal.ZERO).build());

        at1810.runLiveEstimates();
        verify(returnCalculationService, times(1)).calculateAndSave("TTE");

        LiveEstimateScheduler at1812 = schedulerAt(tradingDay.atTime(18, 12));
        at1812.runLiveEstimates();
        verify(returnCalculationService, times(1)).calculateAndSave("TTE");
    }
}
