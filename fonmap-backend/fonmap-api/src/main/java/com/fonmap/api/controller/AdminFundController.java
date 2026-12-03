package com.fonmap.api.controller;

import com.fonmap.api.dto.admin.AdminFundDtos.*;
import com.fonmap.application.service.fund.FundManagementService;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundReport;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundProfileDto;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Admin fon kataloğu yönetimi: listeleme, TEFAS künye sorgulama, ekleme, güncelleme, arşivleme/silme ve geri yükleme.
 */
@RestController
@RequestMapping("/api/v1/admin/funds")
@Slf4j
@Tag(name = "3. Admin — Fon Yönetimi", description = "Fon ekleme, güncelleme, arşivleme, kalıcı silme ve geri yükleme")
@RequiredArgsConstructor
public class AdminFundController {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private final FundRepository fundRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final TefasClient tefasClient;
    private final KapClient kapClient;
    private final PdfImportService pdfImportService;
    private final FundManagementService fundManagementService;
    private final Clock clock;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    private LocalDateTime nowIstanbul() {
        return LocalDateTime.now(clock != null ? clock : Clock.system(ISTANBUL_ZONE));
    }

    private static String extractClientIp(HttpServletRequest request) {
        if (request == null) {
            return "127.0.0.1";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String remote = request.getRemoteAddr();
        return (remote != null && !remote.isBlank()) ? remote : "127.0.0.1";
    }

    private static BigDecimal validateFeeRatio(BigDecimal fee) {
        if (fee.signum() < 0 || fee.compareTo(BigDecimal.ONE) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "annualFeeRatio 0 ile 1 arasında bir oran olmalıdır (örn. %2,5 için 0.025). Gelen: " + fee);
        }
        return fee;
    }

    @GetMapping
    @Operation(summary = "Admin Fon Listesi (Aktif + Arşivlenmiş)")
    public ResponseEntity<List<AdminFundResponse>> getAdminFunds(
            @RequestParam(defaultValue = "false") boolean includeDeleted) {

        List<Fund> funds = includeDeleted
                ? fundRepository.findAllOrderedIncludingDeleted()
                : fundRepository.findAllActiveFundsOrdered();

        List<FundSnapshot> latestSnapshots = includeDeleted
                ? fundSnapshotRepository.findLatestSnapshotsForAllFundsIncludingDeleted()
                : fundSnapshotRepository.findLatestSnapshotsForAllActiveFunds();

        Map<UUID, FundSnapshot> latestByFundId = latestSnapshots.stream()
                .filter(s -> s.getFund() != null && s.getFund().getId() != null)
                .collect(Collectors.toMap(
                        s -> s.getFund().getId(),
                        Function.identity(),
                        (a, b) -> (a.getCreatedAt() != null && b.getCreatedAt() != null
                                && b.getCreatedAt().isAfter(a.getCreatedAt())) ? b : a));

        List<AdminFundResponse> response = funds.stream()
                .map(fund -> toAdminFundResponse(fund, latestByFundId.get(fund.getId())))
                .toList();

        return ResponseEntity.ok(response);
    }

    @GetMapping({"/lookup/{code}", "/tefas-sniff/{code}"})
    @Operation(summary = "TEFAS'tan Fon Künyesi Sorgula")
    public ResponseEntity<FundLookupResponse> lookupFundProfile(
            @Parameter(description = "Fon kodu (Örn: TTE, KHA, ICZ)", example = "TTE") @PathVariable String code) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        log.info("[AdminFundController] TEFAS fon künyesi sorgulanıyor: '{}'", normalizedCode);

        Optional<TefasFundProfileDto> profileOpt = tefasClient.fetchFundProfile(normalizedCode);
        if (profileOpt.isPresent()) {
            TefasFundProfileDto p = profileOpt.get();
            return ResponseEntity.ok(new FundLookupResponse(
                    p.getFundCode(),
                    p.getTitle(),
                    p.getManager(),
                    p.getCategory(),
                    p.getLatestPrice(),
                    p.getAnnualFeeRatio(),
                    true));
        }

        return ResponseEntity.ok(new FundLookupResponse(
                normalizedCode,
                normalizedCode + " Yatırım Fonu",
                "Bilinmeyen Portföy Yönetimi A.Ş.",
                "Hisse Senedi Fonu",
                null,
                new BigDecimal("0.0200"),
                false));
    }

    @PostMapping
    @Operation(summary = "Yeni Takip Fonu Ekle & Otomatik KAP Dağılımını İndir")
    public ResponseEntity<CreateFundResponse> createFund(@Valid @RequestBody CreateFundRequest request) {
        if (request == null || request.code() == null || request.code().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fon kodu boş olamaz!");
        }

        String normalizedCode = request.code().trim().toUpperCase(Locale.ROOT);
        Optional<Fund> existingOpt = fundRepository.findByCodeIncludingDeleted(normalizedCode);
        if (existingOpt.isPresent()) {
            if (existingOpt.get().isDeleted() || Boolean.FALSE.equals(existingOpt.get().getIsActive())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Bu fon kodu arşivde (Arşivlenen Fonlar) kayıtlı: " + normalizedCode
                                + ". Yeni fon olarak eklemek yerine 'Arşivlenen Fonlar' bölümünden geri yükleyebilir veya kalıcı olarak silebilirsiniz.");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Bu fon kodu zaten kayıtlı: " + normalizedCode);
        }

        Locale trLocale = Locale.forLanguageTag("tr-TR");
        String finalTitle = request.title() != null && !request.title().isBlank() ? request.title().trim() : null;
        String finalManager = request.manager() != null && !request.manager().isBlank()
                && !request.manager().trim().toLowerCase(trLocale).equals("otomatik")
                && !request.manager().toLowerCase(trLocale).contains("bilinmeyen")
                && !request.manager().toLowerCase(trLocale).contains("diğer")
                && !request.manager().toLowerCase(Locale.ROOT).contains("diger")
                ? request.manager().trim()
                : null;

        if (finalTitle == null || finalManager == null) {
            try {
                Optional<TefasFundProfileDto> profileOpt = tefasClient.fetchFundProfile(normalizedCode);
                if (profileOpt.isPresent()) {
                    TefasFundProfileDto p = profileOpt.get();
                    if (finalTitle == null) finalTitle = p.getTitle();
                    if (finalManager == null) finalManager = p.getManager();
                }
            } catch (Exception e) {
                log.warn("[AdminFundController] TEFAS künye zenginleştirme uyarısı: Fon='{}' -> {}",
                        normalizedCode, e.getMessage());
            }
        }

        if (finalTitle == null) finalTitle = normalizedCode + " Yatırım Fonu";
        if (finalManager == null) finalManager = "Bilinmeyen Yönetici";

        BigDecimal rawFee = request.annualFeeRatio() != null
                ? validateFeeRatio(request.annualFeeRatio())
                : new BigDecimal("0.0200");

        Fund fund = Fund.builder()
                .code(normalizedCode)
                .title(finalTitle)
                .manager(finalManager)
                .annualFeeRatio(rawFee)
                .isActive(true)
                .displayOrder(request.displayOrder() != null ? request.displayOrder() : 99)
                .build();

        Fund saved = fundRepository.save(fund);

        boolean discovered = false;
        String message = "Fon başarıyla sisteme kaydedildi.";
        LocalDate reportDate = null;
        BigDecimal stockRatio = null;
        BigDecimal totalNetAssetValue = null;

        boolean shouldAutoDiscover = request.autoDiscover() == null || Boolean.TRUE.equals(request.autoDiscover());
        if (shouldAutoDiscover) {
            try {
                KapPdfDto pdfDto = kapClient.fetchPdf(normalizedCode, saved.getManager(), null, saved.getTitle());
                if (pdfDto != null && !pdfDto.isEmpty()) {
                    String effectivePdfUrl = (pdfDto.getPdfUrl() != null && !pdfDto.getPdfUrl().isBlank())
                            ? pdfDto.getPdfUrl()
                            : pdfDto.getSource();
                    LocalDateTime effectivePublishDate = pdfDto.getPublishDate() != null
                            ? pdfDto.getPublishDate()
                            : (pdfDto.getDownloadedAt() != null ? pdfDto.getDownloadedAt() : nowIstanbul());

                    PdfImportService.PdfImportResult importResult = pdfImportService.importPdfReportWithResult(
                            pdfDto.getContent(),
                            normalizedCode,
                            effectivePdfUrl,
                            pdfDto.getSha256Hash(),
                            effectivePublishDate,
                            pdfDto.getDisclosurePeriodDate());
                    FundSnapshot snapshot = importResult.snapshot();
                    discovered = true;
                    reportDate = snapshot.getSnapshotDate();
                    stockRatio = snapshot.getStockRatio();
                    totalNetAssetValue = snapshot.getTotalNetAssetValue();
                    message = "Fon sisteme eklendi ve KAP'tan son dağılım raporu (" + reportDate
                            + ") indirilip başarıyla ayrıştırıldı.";
                } else {
                    message = "Fon kaydedildi ancak KAP'ta bu fon için henüz yayınlanmış portföy dağılım raporu bulunamadı.";
                }
            } catch (Exception e) {
                log.error("[AdminFundController] Fon '{}' otomatik KAP keşif hatası: {}", normalizedCode, e.getMessage(), e);
                message = "Fon sisteme kaydedildi ancak KAP raporu indirilirken hata oluştu: " + e.getMessage();
            }
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FundStateChangedEvent(normalizedCode, "CREATED"));
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(new CreateFundResponse(
                saved.getId(),
                saved.getCode(),
                saved.getTitle(),
                saved.getManager(),
                saved.getAnnualFeeRatio(),
                saved.getIsActive(),
                saved.getDisplayOrder(),
                discovered,
                message,
                reportDate,
                stockRatio,
                totalNetAssetValue));
    }

    @PutMapping("/{code}")
    @Operation(summary = "Fon Bilgilerini Güncelle")
    @Transactional
    public ResponseEntity<CreateFundResponse> updateFund(
            @PathVariable String code,
            @Valid @RequestBody UpdateFundRequest request) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        Fund fund = fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Fon bulunamadı: " + normalizedCode));

        if (request != null) {
            if (request.title() != null && !request.title().isBlank()) {
                fund.setTitle(request.title().trim());
            }
            if (request.manager() != null && !request.manager().isBlank()) {
                fund.setManager(request.manager().trim());
            }
            if (request.annualFeeRatio() != null) {
                fund.setAnnualFeeRatio(validateFeeRatio(request.annualFeeRatio()));
            }
            if (request.isActive() != null) {
                fund.setIsActive(request.isActive());
            }
            if (request.displayOrder() != null) {
                fund.setDisplayOrder(request.displayOrder());
            }
        }

        Fund updated = fundRepository.save(fund);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FundStateChangedEvent(normalizedCode, "UPDATED"));
        }
        log.info("[AdminFundController] Fon güncellendi: '{}'", normalizedCode);

        return ResponseEntity.ok(new CreateFundResponse(
                updated.getId(),
                updated.getCode(),
                updated.getTitle(),
                updated.getManager(),
                updated.getAnnualFeeRatio(),
                updated.getIsActive(),
                updated.getDisplayOrder(),
                false,
                "Fon bilgileri başarıyla güncellendi.",
                null, null, null));
    }

    @DeleteMapping("/{code}")
    @Operation(summary = "Fonu Arşivle (Soft Delete) veya Kalıcı Sil (Hard Delete)")
    public ResponseEntity<DeleteFundResponse> deleteFund(
            @PathVariable String code,
            @RequestParam(defaultValue = "soft") String mode,
            HttpServletRequest httpRequest) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        String normalizedMode = mode != null ? mode.trim().toLowerCase(Locale.ROOT) : "soft";
        String ip = extractClientIp(httpRequest);

        FundManagementService.FundActionResult result;
        if ("soft".equals(normalizedMode)) {
            result = fundManagementService.softDelete(normalizedCode, "admin", ip);
        } else if ("hard".equals(normalizedMode)) {
            result = fundManagementService.hardDelete(normalizedCode, "admin", ip);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Geçersiz silme modu: '" + mode + "'. Yalnızca 'soft' veya 'hard' kullanılabilir.");
        }

        return ResponseEntity.ok(new DeleteFundResponse(
                true,
                result.fundCode(),
                result.mode(),
                result.deletedAt(),
                result.message()));
    }

    @PostMapping("/{code}/restore")
    @Operation(summary = "Arşivlenmiş Fonu Geri Yükle")
    public ResponseEntity<RestoreFundResponse> restoreFund(
            @PathVariable String code,
            HttpServletRequest httpRequest) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        FundManagementService.FundActionResult result = fundManagementService.restore(
                normalizedCode, "admin", extractClientIp(httpRequest));

        return ResponseEntity.ok(new RestoreFundResponse(
                true,
                result.fundCode(),
                result.message()));
    }

    private AdminFundResponse toAdminFundResponse(Fund fund, FundSnapshot latest) {
        LocalDate snapDate = null;
        BigDecimal stockRatio = null;
        BigDecimal tnv = null;
        LocalDate reportDate = null;
        LocalDateTime reportDownloadedAt = null;
        String reportSource = null;
        String reportSha256 = null;
        String reportStatus = null;

        if (latest != null) {
            snapDate = latest.getSnapshotDate();
            stockRatio = latest.getStockRatio();
            tnv = latest.getTotalNetAssetValue();
            if (latest.getReport() != null) {
                FundReport report = latest.getReport();
                reportDate = report.getReportDate();
                reportDownloadedAt = report.getPublishDate() != null ? report.getPublishDate() : report.getCreatedAt();
                reportSource = report.getPdfUrl();
                reportSha256 = report.getPdfSha256();
                reportStatus = report.getStatus() != null ? report.getStatus().name() : "PARSED";
            } else {
                reportDate = latest.getSnapshotDate();
                reportDownloadedAt = latest.getCreatedAt();
                reportStatus = "PARSED";
            }
        }

        return new AdminFundResponse(
                fund.getId(),
                fund.getCode(),
                fund.getTitle(),
                fund.getManager(),
                fund.getAnnualFeeRatio(),
                fund.getIsActive(),
                fund.getDisplayOrder(),
                fund.getDeletedAt(),
                fund.getDeletedBy(),
                snapDate,
                stockRatio,
                tnv,
                reportDate,
                reportDownloadedAt,
                reportSource,
                reportSha256,
                reportStatus);
    }
}
