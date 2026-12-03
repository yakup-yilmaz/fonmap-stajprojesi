package com.fonmap.application.service.fund.event;

/**
 * Bir fon arşivlendiğinde (soft delete), kalıcı silindiğinde (hard delete) veya geri yüklendiğinde yayınlanır.
 */
public record FundStateChangedEvent(String fundCode, String action) {
}
