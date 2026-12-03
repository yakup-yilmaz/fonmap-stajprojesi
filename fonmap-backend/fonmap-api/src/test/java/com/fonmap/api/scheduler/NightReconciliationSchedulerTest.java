package com.fonmap.api.scheduler;

import com.fonmap.application.service.reconciliation.ReconciliationService;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.MarketHolidayRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NightReconciliationSchedulerTest {

    private static final ZoneId IST = ZoneId.of("Europe/Istanbul");

    @Mock
    private FundRepository fundRepository;
    @Mock
    private ReconciliationService reconciliationService;
    @Mock
    private ReconciliationResultRepository reconciliationResultRepository;
    @Mock
    private MarketHolidayRepository marketHolidayRepository;

    @Test
    @DisplayName("Gece 01:00'de hedef işlem günü geri sarılırken hem hafta sonu hem tam gün tatil atlanıp yarım günde durulmalı")
    void shouldSkipFullHolidaysAndKeepHalfDayWhenRewinding() {
        // 30 Ekim Cuma saat 01:00 -> 29 Ekim Perşembe tam tatil -> 28 Ekim Çarşamba yarım gün (işlem günü)
        LocalDateTime fridayNight = LocalDateTime.of(2026, 10, 30, 1, 0);
        LocalDate oct29 = LocalDate.of(2026, 10, 29);
        LocalDate oct28 = LocalDate.of(2026, 10, 28);

        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(oct29)).thenReturn(true);
        when(marketHolidayRepository.existsByHolidayDateAndIsHalfDayFalse(oct28)).thenReturn(false);

        NightReconciliationScheduler scheduler = new NightReconciliationScheduler(
                fundRepository,
                reconciliationService,
                reconciliationResultRepository,
                marketHolidayRepository,
                Clock.fixed(fridayNight.atZone(IST).toInstant(), IST)
        );

        assertEquals(oct28, scheduler.determineTargetTradingDate(fridayNight));
    }
}
