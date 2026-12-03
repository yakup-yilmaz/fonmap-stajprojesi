package com.fonmap.application.service.pdf.event;

import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.calculation.ReturnCalculationService;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * PDF içe aktarma işlemi veritabanına commit edildikten SONRA canlı tahmin ve cache temizliğini yürütür.
 */
@Component
@Slf4j
public class PdfReportImportedEventListener {

    private final FundSnapshotRepository fundSnapshotRepository;
    private final ReturnCalculationService returnCalculationService;
    private final BacktestCacheService backtestCacheService;

    public PdfReportImportedEventListener(
            FundSnapshotRepository fundSnapshotRepository,
            @Lazy ReturnCalculationService returnCalculationService,
            @Autowired(required = false) BacktestCacheService backtestCacheService) {
        this.fundSnapshotRepository = fundSnapshotRepository;
        this.returnCalculationService = returnCalculationService;
        this.backtestCacheService = backtestCacheService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPdfReportImported(PdfReportImportedEvent event) {
        if (event == null) {
            return;
        }

        if (returnCalculationService != null) {
            try {
                log.info("[PdfReportImportedEventListener] Yeni PDF commit edildi, anlık getiri motoru tetikleniyor: Fon='{}'",
                        event.fundCode());
                if (event.snapshotId() != null) {
                    var snapshotOpt = fundSnapshotRepository.findByIdWithFund(event.snapshotId());
                    if (snapshotOpt.isPresent()) {
                        returnCalculationService.calculateAndSave(snapshotOpt.get());
                    } else {
                        returnCalculationService.calculateAndSave(event.fundCode());
                    }
                } else {
                    returnCalculationService.calculateAndSave(event.fundCode());
                }
            } catch (Exception e) {
                log.warn("[PdfReportImportedEventListener] Anlık getiri hesaplaması sırasında uyarı (snapshot güvenle kaydedildi): {}",
                        e.getMessage());
            }
        }

        if (backtestCacheService != null) {
            try {
                backtestCacheService.evict(event.fundCode());
                log.info("[PdfReportImportedEventListener] Fon '{}' için backtest önbelleği temizlendi.", event.fundCode());
            } catch (Exception e) {
                log.warn("[PdfReportImportedEventListener] Backtest önbelleği temizlenirken hata: {}", e.getMessage());
            }
        }
    }
}
