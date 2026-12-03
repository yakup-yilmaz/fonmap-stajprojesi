package com.fonmap.infrastructure.client.kap.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * KAP resmi bildirim sorgu API'sinden (byCriteria) çıkarılan Portföy Dağılım Raporu üst verisi.
 */
public record KapDisclosureMetadata(
        String disclosureId,
        long disclosureIndex,
        LocalDateTime publishDate,
        LocalDate derivedPeriodDate,
        String year,
        String period,
        String summary
) {}
