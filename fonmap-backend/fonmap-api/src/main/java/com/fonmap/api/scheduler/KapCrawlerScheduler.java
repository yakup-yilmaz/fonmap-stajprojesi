package com.fonmap.api.scheduler;

import com.fonmap.application.service.catchup.StartupCatchupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hafta içi belirlenen saatlerde önceki ay dönemine ait eksik KAP portföy raporlarını
 * otomatik tarayıp içe aktaran zamanlayıcı.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class KapCrawlerScheduler {

    private final StartupCatchupService startupCatchupService;

    @Scheduled(cron = "0 0 9,11,14,17,19 * * MON-FRI", zone = "Europe/Istanbul")
    public void runMonthlyKapCrawler() {
        crawlAndImportMissingReports("SCHEDULED");
    }

    public int crawlAndImportMissingReports(String executionType) {
        return startupCatchupService.crawlAndImportMissingKapReports(executionType);
    }
}
