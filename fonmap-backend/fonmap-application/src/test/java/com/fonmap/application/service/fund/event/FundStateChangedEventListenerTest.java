package com.fonmap.application.service.fund.event;

import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.catchup.StartupCatchupService;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FundStateChangedEventListenerTest {

    @Mock
    private BacktestCacheService backtestCacheService;
    @Mock
    private TefasClient tefasClient;
    @Mock
    private StartupCatchupService startupCatchupService;

    private FundStateChangedEventListener listener;

    @BeforeEach
    void setUp() {
        listener = new FundStateChangedEventListener(backtestCacheService, tefasClient, startupCatchupService);
    }

    @Test
    @DisplayName("onFundRestoredAsync yalnızca action=RESTORED için tekil fon telafisini başlatmalı")
    void testOnFundRestoredAsync_OnlyRunsForRestoredAction() {
        listener.onFundRestoredAsync(new FundStateChangedEvent("TTE", "SOFT_DELETED"));
        listener.onFundRestoredAsync(new FundStateChangedEvent("TTE", "HARD_DELETED"));
        listener.onFundRestoredAsync(new FundStateChangedEvent("TTE", "RESTORE_CATCHUP_COMPLETED"));
        verifyNoInteractions(startupCatchupService);

        listener.onFundRestoredAsync(new FundStateChangedEvent("TTE", "RESTORED"));
        verify(startupCatchupService, times(1)).runSingleFundRestoreCatchup("TTE");
    }

    @Test
    @DisplayName("onFundStateChanged tüm durum değişimlerinde Backtest ve TEFAS önbelleğini temizlemeli")
    void testOnFundStateChanged_EvictsCaches() {
        listener.onFundStateChanged(new FundStateChangedEvent("TTE", "RESTORED"));

        verify(backtestCacheService).evict("TTE");
        verify(tefasClient).evictFundCache("TTE");
    }
}
