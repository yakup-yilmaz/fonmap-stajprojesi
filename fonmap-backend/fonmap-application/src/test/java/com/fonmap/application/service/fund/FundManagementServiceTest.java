package com.fonmap.application.service.fund;

import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.domain.entity.AuditLog;
import com.fonmap.domain.entity.Fund;
import com.fonmap.infrastructure.repository.AuditLogRepository;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundReportRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import com.fonmap.infrastructure.repository.ReconciliationResultRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FundManagementServiceTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Mock
    private FundRepository fundRepository;
    @Mock
    private FundReportRepository fundReportRepository;
    @Mock
    private FundSnapshotRepository fundSnapshotRepository;
    @Mock
    private HoldingRepository holdingRepository;
    @Mock
    private DailyHoldingDriftRepository dailyHoldingDriftRepository;
    @Mock
    private EstimateRunRepository estimateRunRepository;
    @Mock
    private EstimateDetailRepository estimateDetailRepository;
    @Mock
    private ReconciliationResultRepository reconciliationResultRepository;
    @Mock
    private AuditLogRepository auditLogRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private FundManagementService service;
    private Clock fixedClock;
    private Fund sampleFund;
    private UUID fundId;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.parse("2026-11-26T15:30:00Z"), ISTANBUL);
        service = new FundManagementService(
                fundRepository,
                fundReportRepository,
                fundSnapshotRepository,
                holdingRepository,
                dailyHoldingDriftRepository,
                estimateRunRepository,
                estimateDetailRepository,
                reconciliationResultRepository,
                auditLogRepository,
                eventPublisher,
                fixedClock
        );

        fundId = UUID.randomUUID();
        sampleFund = Fund.builder()
                .id(fundId)
                .code("TTE")
                .title("İş Portföy Teknoloji Fonu")
                .manager("İş Portföy Yönetimi A.Ş.")
                .annualFeeRatio(new BigDecimal("0.0200"))
                .isActive(true)
                .displayOrder(1)
                .build();
    }

    @Test
    @DisplayName("Soft Delete: Fonu pasife alıp deletedAt/deletedBy işaretlemeli, AuditLog yazmalı ve event yayınlamalı")
    void testSoftDelete_Success() {
        when(fundRepository.findByCodeIncludingDeleted("TTE")).thenReturn(Optional.of(sampleFund));
        when(fundRepository.save(any(Fund.class))).thenAnswer(inv -> inv.getArgument(0));

        FundManagementService.FundActionResult result = service.softDelete("tte", "admin", "10.0.0.1");

        assertEquals("TTE", result.fundCode());
        assertEquals("soft", result.mode());
        assertFalse(result.alreadyInState());
        assertNotNull(result.deletedAt());
        assertFalse(sampleFund.getIsActive());
        assertTrue(sampleFund.isDeleted());
        assertEquals("admin", sampleFund.getDeletedBy());

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(auditCaptor.capture());
        AuditLog logEntry = auditCaptor.getValue();
        assertEquals("FUND_SOFT_DELETED", logEntry.getAction());
        assertEquals("TTE", logEntry.getEntityId());
        assertEquals("10.0.0.1", logEntry.getIpAddress());
        assertTrue(logEntry.getNewValues().contains("\"isActive\":false"));

        verify(eventPublisher).publishEvent(new FundStateChangedEvent("TTE", "SOFT_DELETED"));
    }

    @Test
    @DisplayName("Soft Delete Idempotency: Zaten arşivlenmiş fona tekrar dokunmadan dönmeli")
    void testSoftDelete_IdempotentWhenAlreadyDeleted() {
        sampleFund.setIsActive(false);
        sampleFund.setDeletedAt(LocalDateTime.of(2026, 11, 20, 12, 0));
        sampleFund.setDeletedBy("admin");
        when(fundRepository.findByCodeIncludingDeleted("TTE")).thenReturn(Optional.of(sampleFund));

        FundManagementService.FundActionResult result = service.softDelete("TTE", "admin", "127.0.0.1");

        assertTrue(result.alreadyInState());
        verify(fundRepository, never()).save(any());
        verify(auditLogRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("Hard Delete: Bağımlı tüm tabloları doğru FK sırasıyla temizlemeli (arşivli fonda da çalışmalı)")
    void testHardDelete_OrderedCascadeAndAudit() {
        sampleFund.setIsActive(false);
        sampleFund.setDeletedAt(LocalDateTime.of(2026, 11, 20, 12, 0));
        when(fundRepository.findByCodeIncludingDeleted("TTE")).thenReturn(Optional.of(sampleFund));

        FundManagementService.FundActionResult result = service.hardDelete("TTE", "admin", "127.0.0.1");

        assertEquals("hard", result.mode());
        assertFalse(result.alreadyInState());

        InOrder order = inOrder(
                estimateDetailRepository,
                estimateRunRepository,
                dailyHoldingDriftRepository,
                holdingRepository,
                fundSnapshotRepository,
                fundReportRepository,
                reconciliationResultRepository,
                fundRepository
        );
        order.verify(estimateDetailRepository).deleteByFundId(fundId);
        order.verify(estimateRunRepository).deleteByFundId(fundId);
        order.verify(dailyHoldingDriftRepository).deleteByFundId(fundId);
        order.verify(holdingRepository).deleteByFundId(fundId);
        order.verify(fundSnapshotRepository).deleteByFundId(fundId);
        order.verify(fundReportRepository).deleteByFundId(fundId);
        order.verify(reconciliationResultRepository).deleteByFundId(fundId);
        order.verify(fundRepository).delete(sampleFund);
        order.verify(fundRepository).flush();

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(auditCaptor.capture());
        assertEquals("FUND_HARD_DELETED", auditCaptor.getValue().getAction());
        verify(eventPublisher).publishEvent(new FundStateChangedEvent("TTE", "HARD_DELETED"));
    }

    @Test
    @DisplayName("Restore: Arşivlenmiş fonu tekrar aktifleştirip deletedAt/deletedBy temizlemeli")
    void testRestore_Success() {
        sampleFund.setIsActive(false);
        sampleFund.setDeletedAt(LocalDateTime.of(2026, 11, 20, 12, 0));
        sampleFund.setDeletedBy("admin");
        when(fundRepository.findByCodeIncludingDeleted("TTE")).thenReturn(Optional.of(sampleFund));

        FundManagementService.FundActionResult result = service.restore("TTE", "admin", "127.0.0.1");

        assertEquals("restore", result.mode());
        assertFalse(result.alreadyInState());
        assertNull(result.deletedAt());
        assertTrue(sampleFund.getIsActive());
        assertNull(sampleFund.getDeletedAt());
        assertNull(sampleFund.getDeletedBy());

        verify(fundRepository).save(sampleFund);
        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(auditCaptor.capture());
        assertEquals("FUND_RESTORED", auditCaptor.getValue().getAction());
        verify(eventPublisher).publishEvent(new FundStateChangedEvent("TTE", "RESTORED"));
    }

    @Test
    @DisplayName("Olmayan fon kodu için NoSuchElementException fırlatmalı")
    void testUnknownFund_ThrowsNoSuchElement() {
        when(fundRepository.findByCodeIncludingDeleted("YOK")).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> service.softDelete("YOK", "admin", "127.0.0.1"));
        assertThrows(NoSuchElementException.class, () -> service.hardDelete("YOK", "admin", "127.0.0.1"));
        assertThrows(NoSuchElementException.class, () -> service.restore("YOK", "admin", "127.0.0.1"));
    }
}
