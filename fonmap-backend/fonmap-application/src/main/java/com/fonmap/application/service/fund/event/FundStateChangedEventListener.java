package com.fonmap.application.service.fund.event;

import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.catchup.StartupCatchupService;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Fon durumu değiştiğinde (arşivleme, kalıcı silme, geri yükleme) commit sonrası
 * önbellekleri temizler ve geri yükleme işleminde asenkron tekil fon telafisini başlatır.
 */
@Component
@Slf4j
public class FundStateChangedEventListener {

    private final BacktestCacheService backtestCacheService;
    private final TefasClient tefasClient;
    private final StartupCatchupService startupCatchupService;

    public FundStateChangedEventListener(
            @Autowired(required = false) BacktestCacheService backtestCacheService,
            @Autowired(required = false) TefasClient tefasClient,
            @Autowired(required = false) @Lazy StartupCatchupService startupCatchupService) {
        this.backtestCacheService = backtestCacheService;
        this.tefasClient = tefasClient;
        this.startupCatchupService = startupCatchupService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFundStateChanged(FundStateChangedEvent event) {
        if (event == null || event.fundCode() == null) {
            return;
        }
        if (backtestCacheService != null) {
            try {
                backtestCacheService.evict(event.fundCode());
            } catch (Exception e) {
                log.warn("[FundStateChangedEventListener] Backtest cache temizleme uyarısı: Fon='{}' -> {}",
                        event.fundCode(), e.getMessage());
            }
        }
        if (tefasClient != null) {
            try {
                tefasClient.evictFundCache(event.fundCode());
            } catch (Exception e) {
                log.warn("[FundStateChangedEventListener] TEFAS cache temizleme uyarısı: Fon='{}' -> {}",
                        event.fundCode(), e.getMessage());
            }
        }
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFundRestoredAsync(FundStateChangedEvent event) {
        if (event == null || !"RESTORED".equals(event.action()) || startupCatchupService == null) {
            return;
        }
        try {
            log.info("[FundStateChangedEventListener] Arşivden geri yüklenen fon '{}' için arka plan telafisi başlatılıyor...",
                    event.fundCode());
            startupCatchupService.runSingleFundRestoreCatchup(event.fundCode());
        } catch (Exception e) {
            log.warn("[FundStateChangedEventListener] Fon '{}' geri yükleme telafisi hatası: {}",
                    event.fundCode(), e.getMessage());
        }
    }
}
