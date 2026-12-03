package com.fonmap.api.controller;

import com.fonmap.application.service.backtest.BacktestService;
import com.fonmap.application.service.backtest.dto.BacktestReportDto;
import com.fonmap.application.service.backtest.dto.BacktestRunRequest;
import com.fonmap.application.service.backtest.dto.BatchBacktestResultDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Locale;

/**
 * Admin ekonometrik backtest çalıştırma ve toplu simülasyon uç noktaları.
 */
@RestController
@RequestMapping("/api/v1/admin/backtest")
@Slf4j
@Tag(name = "5. Admin — Backtest Simülasyonu", description = "Tekil ve toplu geriye dönük model doğrulama")
@RequiredArgsConstructor
public class AdminBacktestController {

    private final BacktestService backtestService;

    @GetMapping("/{fundCode}")
    @Operation(summary = "Ekonometrik Backtest Simülasyonu Çalıştır")
    public ResponseEntity<BacktestReportDto> runBacktest(
            @Parameter(description = "Fon kodu", example = "TTE") @PathVariable String fundCode,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {

        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Başlangıç tarihi bitiş tarihinden sonra olamaz!");
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        log.info("[AdminBacktestController] GET /backtest/{} (Aralık: {} - {})", normalizedCode, startDate, endDate);
        return ResponseEntity.ok(backtestService.getOrRunBacktest(normalizedCode, startDate, endDate, false));
    }

    @PostMapping("/{fundCode}/run")
    @Operation(summary = "Parametreli Backtest Simülasyonu Çalıştır (POST)")
    public ResponseEntity<BacktestReportDto> runBacktestPost(
            @PathVariable String fundCode,
            @RequestParam(defaultValue = "false") boolean force,
            @RequestBody(required = false) BacktestRunRequest request) {

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        LocalDate start = request != null ? request.startDate() : null;
        LocalDate end = request != null ? request.endDate() : null;

        if (start != null && end != null && start.isAfter(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Başlangıç tarihi bitiş tarihinden sonra olamaz!");
        }

        log.info("[AdminBacktestController] POST /backtest/{}/run (Aralık: {} - {}, force={})",
                normalizedCode, start, end, force);
        return ResponseEntity.ok(backtestService.getOrRunBacktest(normalizedCode, start, end, force));
    }

    @PostMapping("/run-all")
    @Operation(summary = "Tüm Aktif Fonların Backtest'ini Toplu Çalıştır")
    public ResponseEntity<BatchBacktestResultDto> runAllBacktests(
            @RequestParam(defaultValue = "false") boolean force) {

        log.info("[AdminBacktestController] POST /backtest/run-all (force={})", force);
        return ResponseEntity.ok(backtestService.runAllBacktests(force));
    }
}
