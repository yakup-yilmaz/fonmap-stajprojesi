package com.fonmap.api.config;

import com.fonmap.application.service.catchup.StartupCatchupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Uygulama ayağa kalktıktan sonra arka planda açılış telafi sekansını tetikler.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class StartupCatchupRunner {

    private final StartupCatchupService startupCatchupService;

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        log.info("[StartupCatchupRunner] Uygulama hazır. Açılış telafi sekansı arka planda başlatılıyor...");
        try {
            startupCatchupService.runFullCatchupSequence();
        } catch (Exception e) {
            log.error("[StartupCatchupRunner] Açılış telafi sekansı yürütülürken hata oluştu: {}", e.getMessage(), e);
        }
    }
}
