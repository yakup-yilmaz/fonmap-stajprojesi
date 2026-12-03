package com.fonmap.api.dto.admin;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Admin enstrüman eşleme (alias) onay kuyruğu DTO modelleri.
 */
public final class AdminAliasDtos {

    private AdminAliasDtos() {
    }

    public record PendingAliasResponse(
            Long id,
            String rawName,
            String mappedTicker,
            String mappedTitle,
            BigDecimal confidence,
            LocalDateTime createdAt) {
    }
}
