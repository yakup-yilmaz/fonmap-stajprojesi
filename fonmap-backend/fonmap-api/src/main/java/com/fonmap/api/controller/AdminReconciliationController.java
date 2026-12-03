package com.fonmap.api.controller;

import com.fonmap.application.service.reconciliation.ReconciliationService;
import com.fonmap.application.service.reconciliation.dto.ReconciliationDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * Admin manuel TEFAS gece mutabakatı tetikleme uç noktaları.
 */
@RestController
@RequestMapping("/api/v1/admin/reconcile")
@Slf4j
@Tag(name = "6. Admin — TEFAS Mutabakat", description = "Belirli bir işlem günü için manuel TEFAS mutabakatı")
@RequiredArgsConstructor
public class AdminReconciliationController {

    private final ReconciliationService reconciliationService;

    @PostMapping("/{targetDate}")
    @Operation(summary = "TEFAS Gece Mutabakatını Manuel Çalıştır")
    public ResponseEntity<List<ReconciliationDto>> triggerReconciliation(
            @Parameter(description = "Mutabakat tarihi (YYYY-MM-DD)", example = "2026-11-26")
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate) {

        log.info("[AdminReconciliationController] Manuel mutabakat tetiklendi: Tarih={}", targetDate);
        return ResponseEntity.ok(reconciliationService.reconcileAllActiveFunds(targetDate));
    }
}
