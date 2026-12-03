package com.fonmap.application.service.fund;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Fonların arşivleme (Soft Delete), kalıcı silme (Hard Delete) ve geri yükleme (Restore)
 * yaşam döngüsü işlemlerini AuditLog ve commit sonrası önbellek temizliğiyle birlikte yönetir.
 */
@Service
@Slf4j
public class FundManagementService {

    public static final UUID SYSTEM_ADMIN_UUID = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");

    public record FundActionResult(
            String fundCode,
            String mode,
            boolean alreadyInState,
            LocalDateTime deletedAt,
            String message
    ) {
    }

    private final FundRepository fundRepository;
    private final FundReportRepository fundReportRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final HoldingRepository holdingRepository;
    private final DailyHoldingDriftRepository dailyHoldingDriftRepository;
    private final EstimateRunRepository estimateRunRepository;
    private final EstimateDetailRepository estimateDetailRepository;
    private final ReconciliationResultRepository reconciliationResultRepository;
    private final AuditLogRepository auditLogRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public FundManagementService(
            FundRepository fundRepository,
            FundReportRepository fundReportRepository,
            FundSnapshotRepository fundSnapshotRepository,
            HoldingRepository holdingRepository,
            DailyHoldingDriftRepository dailyHoldingDriftRepository,
            EstimateRunRepository estimateRunRepository,
            EstimateDetailRepository estimateDetailRepository,
            ReconciliationResultRepository reconciliationResultRepository,
            AuditLogRepository auditLogRepository,
            ApplicationEventPublisher eventPublisher) {
        this(fundRepository, fundReportRepository, fundSnapshotRepository, holdingRepository,
                dailyHoldingDriftRepository, estimateRunRepository, estimateDetailRepository,
                reconciliationResultRepository, auditLogRepository, eventPublisher,
                Clock.system(ZoneId.of("Europe/Istanbul")));
    }

    @Autowired
    public FundManagementService(
            FundRepository fundRepository,
            FundReportRepository fundReportRepository,
            FundSnapshotRepository fundSnapshotRepository,
            HoldingRepository holdingRepository,
            DailyHoldingDriftRepository dailyHoldingDriftRepository,
            EstimateRunRepository estimateRunRepository,
            EstimateDetailRepository estimateDetailRepository,
            ReconciliationResultRepository reconciliationResultRepository,
            AuditLogRepository auditLogRepository,
            ApplicationEventPublisher eventPublisher,
            Clock clock) {
        this.fundRepository = fundRepository;
        this.fundReportRepository = fundReportRepository;
        this.fundSnapshotRepository = fundSnapshotRepository;
        this.holdingRepository = holdingRepository;
        this.dailyHoldingDriftRepository = dailyHoldingDriftRepository;
        this.estimateRunRepository = estimateRunRepository;
        this.estimateDetailRepository = estimateDetailRepository;
        this.reconciliationResultRepository = reconciliationResultRepository;
        this.auditLogRepository = auditLogRepository;
        this.eventPublisher = eventPublisher;
        this.clock = clock != null ? clock : Clock.system(ZoneId.of("Europe/Istanbul"));
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * Fonu arşivler (soft delete), vitrinden kaldırır ve denetim kaydı ile durum değişikliği olayı yayınlar.
     */
    @Transactional(rollbackFor = Exception.class)
    public FundActionResult softDelete(String code, String actor, String ipAddress) {
        String normalizedCode = normalizeCode(code);
        Fund fund = fundRepository.findByCodeIncludingDeleted(normalizedCode)
                .orElseThrow(() -> new NoSuchElementException("Fon bulunamadı: " + normalizedCode));

        if (fund.isDeleted()) {
            return new FundActionResult(
                    normalizedCode,
                    "soft",
                    true,
                    fund.getDeletedAt(),
                    "Fon zaten arşivlenmiş durumda.");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        String effectiveActor = normalizeActor(actor);
        String effectiveIp = normalizeIp(ipAddress);

        Map<String, Object> oldValues = snapshotFundState(fund);
        fund.setIsActive(false);
        fund.setDeletedAt(now);
        fund.setDeletedBy(effectiveActor);
        fundRepository.save(fund);

        Map<String, Object> newValues = snapshotFundState(fund);
        writeAuditLog("FUND_SOFT_DELETED", normalizedCode, oldValues, newValues, effectiveIp, now);
        publishStateChange(normalizedCode, "SOFT_DELETED");

        log.info("[FundManagementService] Fon arşivlendi (soft delete): '{}' by '{}'", normalizedCode, effectiveActor);
        return new FundActionResult(
                normalizedCode,
                "soft",
                false,
                now,
                "Fon arşivlendi ve vitrinden/canlı tahminlerden kaldırıldı. Geçmiş veriler korundu.");
    }

    /**
     * Fonu ve tüm ilişkili portföy, drift, tahmin ve mutabakat kayıtlarını veritabanından kalıcı olarak siler.
     */
    @Transactional(rollbackFor = Exception.class)
    public FundActionResult hardDelete(String code, String actor, String ipAddress) {
        String normalizedCode = normalizeCode(code);
        Fund fund = fundRepository.findByCodeIncludingDeleted(normalizedCode)
                .orElseThrow(() -> new NoSuchElementException("Fon bulunamadı: " + normalizedCode));

        LocalDateTime now = LocalDateTime.now(clock);
        String effectiveActor = normalizeActor(actor);
        String effectiveIp = normalizeIp(ipAddress);

        Map<String, Object> oldValues = snapshotFundState(fund);
        oldValues.put("title", fund.getTitle());
        oldValues.put("manager", fund.getManager());

        UUID fundId = fund.getId();
        estimateDetailRepository.deleteByFundId(fundId);
        estimateRunRepository.deleteByFundId(fundId);
        dailyHoldingDriftRepository.deleteByFundId(fundId);
        holdingRepository.deleteByFundId(fundId);
        fundSnapshotRepository.deleteByFundId(fundId);
        fundReportRepository.deleteByFundId(fundId);
        reconciliationResultRepository.deleteByFundId(fundId);
        fundRepository.delete(fund);
        fundRepository.flush();

        Map<String, Object> newValues = new LinkedHashMap<>();
        newValues.put("permanentlyDeleted", true);
        newValues.put("deletedBy", effectiveActor);
        newValues.put("deletedAt", now);

        writeAuditLog("FUND_HARD_DELETED", normalizedCode, oldValues, newValues, effectiveIp, now);
        publishStateChange(normalizedCode, "HARD_DELETED");

        log.info("[FundManagementService] Fon ve tüm bağlı kayıtları kalıcı silindi (hard delete): '{}' by '{}'",
                normalizedCode, effectiveActor);
        return new FundActionResult(
                normalizedCode,
                "hard",
                false,
                now,
                "Fon ve tüm ilişkili portföy/tahmin verileri kalıcı olarak silindi.");
    }

    /**
     * Arşivlenmiş fonu tekrar aktifleştirir ve commit sonrası telafi akışı için olay yayınlar.
     */
    @Transactional(rollbackFor = Exception.class)
    public FundActionResult restore(String code, String actor, String ipAddress) {
        String normalizedCode = normalizeCode(code);
        Fund fund = fundRepository.findByCodeIncludingDeleted(normalizedCode)
                .orElseThrow(() -> new NoSuchElementException("Fon bulunamadı: " + normalizedCode));

        if (!fund.isDeleted() && Boolean.TRUE.equals(fund.getIsActive())) {
            return new FundActionResult(
                    normalizedCode,
                    "restore",
                    true,
                    null,
                    "Fon zaten aktif durumda.");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        String effectiveActor = normalizeActor(actor);
        String effectiveIp = normalizeIp(ipAddress);

        Map<String, Object> oldValues = snapshotFundState(fund);
        fund.setIsActive(true);
        fund.setDeletedAt(null);
        fund.setDeletedBy(null);
        fundRepository.save(fund);

        Map<String, Object> newValues = snapshotFundState(fund);
        newValues.put("restoredBy", effectiveActor);
        writeAuditLog("FUND_RESTORED", normalizedCode, oldValues, newValues, effectiveIp, now);
        publishStateChange(normalizedCode, "RESTORED");

        log.info("[FundManagementService] Fon geri yüklendi (restore): '{}' by '{}'", normalizedCode, effectiveActor);
        return new FundActionResult(
                normalizedCode,
                "restore",
                false,
                null,
                "Fon başarıyla geri yüklendi ve tekrar aktifleştirildi.");
    }

    private void publishStateChange(String fundCode, String action) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FundStateChangedEvent(fundCode, action));
        }
    }

    private void writeAuditLog(
            String action,
            String fundCode,
            Map<String, Object> oldValues,
            Map<String, Object> newValues,
            String ipAddress,
            LocalDateTime now) {
        AuditLog entry = AuditLog.builder()
                .userId(SYSTEM_ADMIN_UUID)
                .action(action)
                .entityName("Fund")
                .entityId(fundCode)
                .oldValues(toJson(oldValues))
                .newValues(toJson(newValues))
                .ipAddress(ipAddress)
                .createdAt(now)
                .build();
        auditLogRepository.save(entry);
    }

    private String toJson(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            log.warn("[FundManagementService] Audit JSON serileştirme uyarısı: {}", e.getMessage());
            return null;
        }
    }

    private static Map<String, Object> snapshotFundState(Fund fund) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("id", fund.getId() != null ? fund.getId().toString() : null);
        state.put("code", fund.getCode());
        state.put("isActive", fund.getIsActive());
        state.put("deletedAt", fund.getDeletedAt());
        state.put("deletedBy", fund.getDeletedBy());
        return state;
    }

    private static String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz.");
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeActor(String actor) {
        return (actor != null && !actor.isBlank()) ? actor.trim() : "admin";
    }

    private static String normalizeIp(String ipAddress) {
        if (ipAddress == null || ipAddress.isBlank()) {
            return "127.0.0.1";
        }
        String trimmed = ipAddress.trim();
        return trimmed.length() > 45 ? trimmed.substring(0, 45) : trimmed;
    }
}
