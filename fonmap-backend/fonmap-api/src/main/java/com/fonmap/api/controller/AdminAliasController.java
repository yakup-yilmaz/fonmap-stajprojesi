package com.fonmap.api.controller;

import com.fonmap.api.dto.admin.AdminAliasDtos.PendingAliasResponse;
import com.fonmap.domain.entity.InstrumentAlias;
import com.fonmap.infrastructure.repository.InstrumentAliasRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Admin enstrüman eşleme (alias) onay yönetimi.
 */
@RestController
@RequestMapping("/api/v1/admin/aliases")
@Slf4j
@Tag(name = "7. Admin — Enstrüman Eşleme", description = "Onay bekleyen şirket unvanı eşleştirmeleri")
@RequiredArgsConstructor
public class AdminAliasController {

    private final InstrumentAliasRepository instrumentAliasRepository;

    @GetMapping("/pending")
    @Operation(summary = "Onay Bekleyen Hisse Eşleşmeleri")
    public ResponseEntity<List<PendingAliasResponse>> getPendingAliases() {
        List<InstrumentAlias> unapproved = instrumentAliasRepository.findAllUnapprovedWithInstrument();
        List<PendingAliasResponse> response = unapproved.stream()
                .map(a -> new PendingAliasResponse(
                        a.getId(),
                        a.getRawName(),
                        a.getInstrument() != null ? a.getInstrument().getTicker() : "TANIMSIZ",
                        a.getInstrument() != null ? a.getInstrument().getTitle() : "TANIMSIZ",
                        a.getMatchConfidence(),
                        a.getCreatedAt()))
                .toList();
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{id}/approve")
    @Operation(summary = "Hisse Eşleşmesini Onayla")
    public ResponseEntity<String> approveAlias(@PathVariable Long id) {
        InstrumentAlias alias = instrumentAliasRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Alias kaydı bulunamadı: " + id));
        alias.setIsApproved(true);
        instrumentAliasRepository.save(alias);
        log.info("[AdminAliasController] Alias onaylandı: ID={}", id);
        return ResponseEntity.ok("Alias (ID: " + id + ") başarıyla onaylandı.");
    }
}
