package com.fonmap.api.controller;

import com.fonmap.api.dto.admin.AdminReportDtos.*;
import com.fonmap.application.service.backtest.BacktestCacheService;
import com.fonmap.application.service.fund.event.FundStateChangedEvent;
import com.fonmap.application.service.pdf.PdfImportService;
import com.fonmap.application.service.pdf.dto.PdfPreviewResponse;
import com.fonmap.application.service.pdf.exception.DuplicateReportForOtherFundException;
import com.fonmap.domain.entity.Fund;
import com.fonmap.domain.entity.FundReport;
import com.fonmap.domain.entity.FundSnapshot;
import com.fonmap.domain.entity.Holding;
import com.fonmap.infrastructure.client.kap.KapClient;
import com.fonmap.infrastructure.client.kap.dto.KapPdfDto;
import com.fonmap.infrastructure.client.tefas.TefasClient;
import com.fonmap.infrastructure.client.tefas.dto.TefasFundProfileDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.repository.DailyHoldingDriftRepository;
import com.fonmap.infrastructure.repository.EstimateDetailRepository;
import com.fonmap.infrastructure.repository.EstimateRunRepository;
import com.fonmap.infrastructure.repository.FundReportRepository;
import com.fonmap.infrastructure.repository.FundRepository;
import com.fonmap.infrastructure.repository.FundSnapshotRepository;
import com.fonmap.infrastructure.repository.HoldingRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Admin KAP portföy dağılım raporu yükleme, önizleme, URL/otomatik indirme, arşiv listeleme ve silme uçları.
 */
@RestController
@RequestMapping("/api/v1/admin/funds")
@Slf4j
@Tag(name = "4. Admin — KAP Rapor Yönetimi", description = "PDF yükleme, dry-run önizleme, KAP keşfi ve rapor silme")
@RequiredArgsConstructor
public class AdminReportController {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final Set<String> ALLOWED_KAP_HOSTS = Set.of("kap.org.tr", "www.kap.org.tr");

    private final PdfImportService pdfImportService;
    private final KapClient kapClient;
    private final TefasClient tefasClient;
    private final FundRepository fundRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final FundReportRepository fundReportRepository;
    private final HoldingRepository holdingRepository;
    private final EstimateRunRepository estimateRunRepository;
    private final EstimateDetailRepository estimateDetailRepository;
    private final DailyHoldingDriftRepository dailyHoldingDriftRepository;
    private final BacktestCacheService backtestCacheService;
    private final Clock clock;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    private static String truncateSource(String prefix, String value) {
        String safe = (value != null && !value.isBlank()) ? value.trim() : "unknown";
        String combined = prefix + safe;
        return combined.length() > 500 ? combined.substring(0, 500) : combined;
    }

    private LocalDateTime nowIstanbul() {
        return LocalDateTime.now(clock != null ? clock : Clock.system(ISTANBUL_ZONE));
    }

    static String validateKapUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "KAP PDF URL'si boş olamaz!");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Geçersiz URL formatı: " + trimmed);
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Güvenlik kuralı: Yalnızca HTTPS protokolüne izin verilir.");
        }
        if (host == null || !ALLOWED_KAP_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Güvenlik kuralı: Yalnızca resmi kap.org.tr / www.kap.org.tr adreslerine izin verilir.");
        }
        if (uri.getUserInfo() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Güvenlik kuralı: URL içinde kimlik bilgisi (userinfo) kullanılamaz.");
        }
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Güvenlik kuralı: Standart dışı port kullanımına izin verilmez.");
        }
        return trimmed;
    }

    @PostMapping(value = "/{code}/upload-report", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Manuel KAP PDF Raporu Yükle")
    public ResponseEntity<UploadReportResponse> uploadPdfReport(
            @Parameter(description = "Hedef fon kodu", example = "TTE") @PathVariable String code,
            @RequestParam("file") MultipartFile file) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Yüklenen PDF dosyası boş olamaz!");
        }

        try {
            byte[] bytes = file.getBytes();
            String sha256 = kapClient.calculateSha256(bytes);

            PdfImportService.PdfImportResult importResult = pdfImportService.importPdfReportWithResult(
                    bytes,
                    normalizedCode,
                    truncateSource("MANUAL_UPLOAD:", file.getOriginalFilename()),
                    sha256,
                    nowIstanbul());
            FundSnapshot snapshot = importResult.snapshot();
            String message = importResult.alreadyImported()
                    ? "Bu PDF dosyası sistemde zaten kayıtlı. Mevcut portföy snapshot'ı korundu."
                    : "PDF başarıyla ayrıştırıldı ve yeni portföy snapshot'ı devreye alındı.";

            return ResponseEntity.ok(new UploadReportResponse(
                    snapshot.getId().toString(),
                    normalizedCode,
                    snapshot.getSnapshotDate(),
                    snapshot.getTotalNetAssetValue(),
                    snapshot.getStockRatio(),
                    snapshot.getViopCashRatio(),
                    snapshot.getIsSuspicious(),
                    message,
                    importResult.alreadyImported()));

        } catch (DuplicateReportForOtherFundException | ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AdminReportController] PDF içeri aktarılırken hata: {}", e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "PDF işlenemedi: " + e.getMessage());
        }
    }

    @PostMapping(value = "/{code}/preview-pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "PDF Raporu Önizle (Dry-Run)")
    public ResponseEntity<PdfPreviewResponse> previewPdfReport(
            @PathVariable String code,
            @RequestParam("file") MultipartFile file) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Yüklenen PDF dosyası boş olamaz!");
        }

        try {
            return ResponseEntity.ok(pdfImportService.previewPdfReport(file.getBytes(), normalizedCode));
        } catch (Exception e) {
            log.error("[AdminReportController] PDF önizleme hatası: Fon='{}' -> {}", normalizedCode, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "PDF önizleme başarısız: " + e.getMessage());
        }
    }

    @PostMapping("/{code}/fetch-report-url")
    @Operation(summary = "KAP Bildirim Linkinden PDF İndir ve İşle (SSRF Korumalı)")
    public ResponseEntity<UploadReportResponse> fetchReportFromUrl(
            @PathVariable String code,
            @Valid @RequestBody FetchUrlRequest request) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        String pdfUrl = validateKapUrl(request != null ? request.url() : null);

        try {
            KapPdfDto pdfDto = kapClient.downloadFromUrl(normalizedCode, pdfUrl);
            String effectiveUrl = (pdfDto.getPdfUrl() != null && !pdfDto.getPdfUrl().isBlank())
                    ? (pdfDto.getPdfUrl().length() > 500 ? pdfDto.getPdfUrl().substring(0, 500) : pdfDto.getPdfUrl())
                    : truncateSource("KAP_URL:", pdfUrl);

            PdfImportService.PdfImportResult importResult = pdfImportService.importPdfReportWithResult(
                    pdfDto.getContent(),
                    normalizedCode,
                    effectiveUrl,
                    pdfDto.getSha256Hash(),
                    pdfDto.getPublishDate() != null ? pdfDto.getPublishDate() : nowIstanbul(),
                    pdfDto.getDisclosurePeriodDate());
            FundSnapshot snapshot = importResult.snapshot();

            return ResponseEntity.ok(new UploadReportResponse(
                    snapshot.getId().toString(),
                    normalizedCode,
                    snapshot.getSnapshotDate(),
                    snapshot.getTotalNetAssetValue(),
                    snapshot.getStockRatio(),
                    snapshot.getViopCashRatio(),
                    snapshot.getIsSuspicious(),
                    importResult.alreadyImported()
                            ? "KAP URL'sindeki PDF sistemde zaten kayıtlı. Mevcut portföy korundu."
                            : "KAP URL'sindeki PDF başarıyla indirildi, ayrıştırıldı ve yeni portföy snapshot'ı devreye alındı.",
                    importResult.alreadyImported()));

        } catch (DuplicateReportForOtherFundException | ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AdminReportController] KAP URL indirme hatası: {}", e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "KAP PDF işlenemedi: " + e.getMessage());
        }
    }

    @PostMapping("/{code}/discover-report")
    @Operation(summary = "KAP'tan Otomatik Rapor Keşfet ve İndir")
    public ResponseEntity<UploadReportResponse> autoDiscoverReport(@PathVariable String code) {
        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        log.info("[AdminReportController] Otomatik KAP keşfi tetiklendi: Fon='{}'", normalizedCode);

        try {
            Fund fund = fundRepository.findByCode(normalizedCode)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Fon bulunamadı: " + normalizedCode));

            List<FundSnapshot> existingSnapshots = fundSnapshotRepository.findLatestByFundCode(normalizedCode, PageRequest.of(0, 1));
            FundSnapshot activeSnapshot = existingSnapshots.isEmpty() ? null : existingSnapshots.get(0);
            LocalDate latestDbDate = activeSnapshot != null ? activeSnapshot.getSnapshotDate() : null;

            KapPdfDto pdfDto = kapClient.fetchPdf(normalizedCode, fund.getManager(), null, fund.getTitle());
            if (pdfDto == null || pdfDto.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "KAP'ta ve arşivde '" + normalizedCode + "' fonu için dağılım raporu bulunamadı.");
            }

            if (pdfDto.getSha256Hash() != null && !pdfDto.getSha256Hash().isBlank()) {
                Optional<FundReport> existingReportOpt = fundReportRepository
                        .findByFundIdAndPdfSha256(fund.getId(), pdfDto.getSha256Hash());
                if (existingReportOpt.isPresent() && activeSnapshot != null) {
                    List<Holding> activeHoldings = holdingRepository.findBySnapshotIdWithInstrument(activeSnapshot.getId());
                    if (!activeHoldings.isEmpty()) {
                        String msg = "KAP denetlendi: KAP'taki en son resmi rapor ("
                                + (latestDbDate != null ? latestDbDate : "")
                                + ") zaten sistemde kayıtlı ve portföy ağırlıkları aktif (SHA-256 doğrulandı, mükerrer aktarım engellendi).";
                        return ResponseEntity.ok(new UploadReportResponse(
                                activeSnapshot.getId().toString(),
                                normalizedCode,
                                activeSnapshot.getSnapshotDate(),
                                activeSnapshot.getTotalNetAssetValue(),
                                activeSnapshot.getStockRatio(),
                                activeSnapshot.getViopCashRatio(),
                                activeSnapshot.getIsSuspicious(),
                                msg,
                                true));
                    }
                }
            }

            LocalDate kapPublishLocalDate = pdfDto.getPublishDate() != null ? pdfDto.getPublishDate().toLocalDate() : null;
            ParsedPortfolioReportDto parsed = null;
            LocalDate kapReportDate = null;
            try {
                parsed = pdfImportService.parsePortfolioReport(pdfDto.getContent(), normalizedCode, kapPublishLocalDate);
                if (parsed != null) {
                    if (parsed.getReportDate() == null && pdfDto.getDisclosurePeriodDate() != null) {
                        parsed.setReportDate(pdfDto.getDisclosurePeriodDate());
                    }
                    kapReportDate = parsed.getReportDate();
                }
            } catch (Exception e) {
                log.warn("[AdminReportController] Fon '{}' KAP PDF ayrıştırma uyarısı: {}", normalizedCode, e.getMessage());
            }

            if (activeSnapshot != null && latestDbDate != null && kapReportDate != null && !kapReportDate.isAfter(latestDbDate)) {
                List<Holding> activeHoldings = holdingRepository.findBySnapshotIdWithInstrument(activeSnapshot.getId());
                if (!activeHoldings.isEmpty()) {
                    String protectMessage = "KAP denetlendi: KAP'taki en son resmi bildirim dönemi (" + kapReportDate
                            + ") zaten sistemde kayıtlı (" + latestDbDate
                            + "). Sistemdeki portföy güncel olduğu için mevcut çalışan portföy korundu (Mükerrer aktarım engellendi).";
                    return ResponseEntity.ok(new UploadReportResponse(
                            activeSnapshot.getId().toString(),
                            normalizedCode,
                            activeSnapshot.getSnapshotDate(),
                            activeSnapshot.getTotalNetAssetValue(),
                            activeSnapshot.getStockRatio(),
                            activeSnapshot.getViopCashRatio(),
                            activeSnapshot.getIsSuspicious(),
                            protectMessage,
                            true));
                }
            }

            String effectivePdfUrl = (pdfDto.getPdfUrl() != null && !pdfDto.getPdfUrl().isBlank())
                    ? pdfDto.getPdfUrl()
                    : pdfDto.getSource();
            LocalDateTime effectivePublishDate = pdfDto.getPublishDate() != null
                    ? pdfDto.getPublishDate()
                    : (pdfDto.getDownloadedAt() != null ? pdfDto.getDownloadedAt() : nowIstanbul());

            PdfImportService.PdfImportResult importResult = parsed != null
                    ? pdfImportService.importParsedReport(
                            parsed, normalizedCode, effectivePdfUrl, pdfDto.getSha256Hash(),
                            effectivePublishDate, pdfDto.getDisclosurePeriodDate())
                    : pdfImportService.importPdfReportWithResult(
                            pdfDto.getContent(), normalizedCode, effectivePdfUrl, pdfDto.getSha256Hash(),
                            effectivePublishDate, pdfDto.getDisclosurePeriodDate());

            FundSnapshot snapshot = importResult.snapshot();
            boolean isAlreadyImported = importResult.alreadyImported();

            String message = isAlreadyImported
                    ? "KAP denetlendi: '" + normalizedCode + "' için en güncel resmi rapor ("
                            + snapshot.getSnapshotDate()
                            + ") zaten sistemde kayıtlı ve portföy ağırlıkları aktif (Mevcut çalışan portföy korundu)."
                    : "KAP'ta yeni dönem dağılım raporu (" + snapshot.getSnapshotDate()
                            + ") tespit edildi ve sistemdeki portföy güncellendi!"
                            + (latestDbDate != null ? " (Önceki dönem: " + latestDbDate + ")" : "");

            return ResponseEntity.ok(new UploadReportResponse(
                    snapshot.getId().toString(),
                    normalizedCode,
                    snapshot.getSnapshotDate(),
                    snapshot.getTotalNetAssetValue(),
                    snapshot.getStockRatio(),
                    snapshot.getViopCashRatio(),
                    snapshot.getIsSuspicious(),
                    message,
                    isAlreadyImported));

        } catch (DuplicateReportForOtherFundException | ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AdminReportController] Otomatik KAP keşif hatası: {}", e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Otomatik keşif hatası: " + e.getMessage());
        }
    }

    @PostMapping("/{code}/preview-kap")
    @Operation(summary = "KAP'tan En Son PDF'i İndir ve Önizle (Dry-Run)")
    public ResponseEntity<PdfPreviewResponse> previewKapReport(@PathVariable String code) {
        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        try {
            Optional<Fund> fundOpt = fundRepository.findByCode(normalizedCode);
            String manager = fundOpt.map(Fund::getManager).orElse(null);
            String title = fundOpt.map(Fund::getTitle).orElse(null);

            if (title == null || manager == null) {
                try {
                    Optional<TefasFundProfileDto> profileOpt = tefasClient.fetchFundProfile(normalizedCode);
                    if (profileOpt.isPresent()) {
                        if (title == null) title = profileOpt.get().getTitle();
                        if (manager == null) manager = profileOpt.get().getManager();
                    }
                } catch (Exception e) {
                    log.warn("[AdminReportController] TEFAS künye tamamlama uyarısı: {}", e.getMessage());
                }
            }

            KapPdfDto pdfDto = kapClient.fetchPdf(normalizedCode, manager, null, title);
            if (pdfDto == null || pdfDto.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "KAP'ta '" + normalizedCode + "' fonu için dağılım raporu PDF'i bulunamadı.");
            }

            LocalDate kapPublishLocalDate = pdfDto.getPublishDate() != null ? pdfDto.getPublishDate().toLocalDate() : null;
            PdfPreviewResponse previewResponse = pdfImportService.previewPdfReport(
                    pdfDto.getContent(), normalizedCode, kapPublishLocalDate);
            if (previewResponse.getReportDate() == null && pdfDto.getDisclosurePeriodDate() != null) {
                previewResponse.setReportDate(pdfDto.getDisclosurePeriodDate());
            }
            return ResponseEntity.ok(previewResponse);

        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception e) {
            log.error("[AdminReportController] KAP PDF önizleme hatası: Fon='{}' -> {}", normalizedCode, e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "KAP PDF önizleme başarısız: " + e.getMessage());
        }
    }

    @GetMapping("/{code}/reports")
    @Operation(summary = "Fonun Aktif ve Geçmiş Rapor Dosyaları Arşivi")
    public ResponseEntity<FundReportHistoryResponse> getFundReportHistory(@PathVariable String code) {
        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        Fund fund = fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Fon bulunamadı: " + normalizedCode));

        List<FundSnapshot> snapshots = fundSnapshotRepository.findAllByFundCodeOrderByDateDesc(normalizedCode);

        FundReportItemDto activeReport = null;
        List<FundReportItemDto> previousReports = new ArrayList<>();

        for (int i = 0; i < snapshots.size(); i++) {
            FundSnapshot snap = snapshots.get(i);
            FundReport report = snap.getReport();
            boolean isActive = (i == 0);

            String fileName = report != null && report.getPdfUrl() != null ? report.getPdfUrl()
                    : (normalizedCode + "_" + snap.getSnapshotDate() + ".pdf");
            LocalDateTime dlAt = report != null
                    ? (report.getPublishDate() != null ? report.getPublishDate() : report.getCreatedAt())
                    : snap.getCreatedAt();
            String sha = report != null ? report.getPdfSha256() : null;
            String source = report != null && report.getPdfUrl() != null ? report.getPdfUrl() : "DB_SNAPSHOT";
            String status = report != null && report.getStatus() != null ? report.getStatus().name() : "PARSED";

            FundReportItemDto item = new FundReportItemDto(
                    snap.getId(),
                    report != null ? report.getId() : null,
                    fileName,
                    snap.getSnapshotDate(),
                    dlAt,
                    source,
                    sha,
                    snap.getTotalNetAssetValue(),
                    snap.getStockRatio(),
                    snap.getViopCashRatio(),
                    status,
                    isActive);

            if (isActive) {
                activeReport = item;
            } else {
                previousReports.add(item);
            }
        }

        List<DiskReportFileDto> diskFiles = new ArrayList<>();
        for (Path p : kapClient.findAllSamplePdfFiles(normalizedCode)) {
            try {
                String fname = p.getFileName().toString();
                long size = Files.size(p);
                BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
                boolean isCurrent = activeReport != null && activeReport.fileName() != null
                        && (activeReport.fileName().contains(fname)
                                || (activeReport.source() != null && activeReport.source().contains(fname)));
                diskFiles.add(new DiskReportFileDto(fname, size, size / 1024.0, attrs.lastModifiedTime().toString(), isCurrent));
            } catch (Exception ignored) {
            }
        }

        return ResponseEntity.ok(new FundReportHistoryResponse(
                fund.getCode(), fund.getTitle(), activeReport, previousReports, diskFiles));
    }

    @PostMapping("/{code}/load-disk-file")
    @Operation(summary = "Diskteki Arşiv PDF Dosyasını Yükle ve Devreye Al")
    public ResponseEntity<UploadReportResponse> loadDiskFile(
            @PathVariable String code,
            @RequestParam String fileName) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        if (fileName == null || fileName.isBlank() || fileName.contains("..")
                || fileName.contains("/") || fileName.contains("\\")) {
            throw new IllegalArgumentException("Geçersiz veya güvensiz dosya adı formatı: " + fileName);
        }

        try {
            KapPdfDto pdfDto = kapClient.loadSpecificSampleFile(normalizedCode, fileName);
            PdfImportService.PdfImportResult importResult = pdfImportService.importPdfReportWithResult(
                    pdfDto.getContent(),
                    normalizedCode,
                    truncateSource("DISK_FILE:", fileName),
                    pdfDto.getSha256Hash(),
                    nowIstanbul());
            FundSnapshot snapshot = importResult.snapshot();
            String message = importResult.alreadyImported()
                    ? "Diskteki dosya ('" + fileName + "') sistemde zaten kayıtlı. Mevcut portföy snapshot'ı korundu."
                    : "Diskteki dosya ('" + fileName + "') başarıyla devreye alındı ve yeni portföy snapshot'ı oluşturuldu.";

            return ResponseEntity.ok(new UploadReportResponse(
                    snapshot.getId().toString(),
                    normalizedCode,
                    snapshot.getSnapshotDate(),
                    snapshot.getTotalNetAssetValue(),
                    snapshot.getStockRatio(),
                    snapshot.getViopCashRatio(),
                    snapshot.getIsSuspicious(),
                    message,
                    importResult.alreadyImported()));
        } catch (DuplicateReportForOtherFundException | ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AdminReportController] Disk dosyası yükleme hatası: {}", e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Dosya işlenemedi: " + e.getMessage());
        }
    }

    @DeleteMapping("/{code}/reports/{reportId}")
    @Operation(summary = "Hatalı Portföy Raporunu ve İlişkili Snapshot'ı Sil")
    @Transactional
    public ResponseEntity<DeleteReportResponse> deleteReport(
            @PathVariable String code,
            @PathVariable UUID reportId) {

        String normalizedCode = code.trim().toUpperCase(Locale.ROOT);
        FundReport report = fundReportRepository.findById(reportId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rapor kaydı bulunamadı: " + reportId));

        if (report.getFund() == null || !report.getFund().getCode().equalsIgnoreCase(normalizedCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rapor fon kodu ile uyuşmuyor!");
        }

        Optional<FundSnapshot> snapshotOpt = fundSnapshotRepository.findByReportId(reportId);
        if (snapshotOpt.isPresent()) {
            FundSnapshot snapshot = snapshotOpt.get();
            UUID snapshotId = snapshot.getId();
            estimateDetailRepository.deleteBySnapshotId(snapshotId);
            estimateRunRepository.deleteBySnapshotId(snapshotId);
            dailyHoldingDriftRepository.deleteBySnapshotId(snapshotId);
            holdingRepository.deleteBySnapshotId(snapshotId);
            fundSnapshotRepository.delete(snapshot);
        }

        fundReportRepository.delete(report);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FundStateChangedEvent(normalizedCode, "REPORT_DELETED"));
        } else if (backtestCacheService != null) {
            backtestCacheService.evict(normalizedCode);
        }

        log.info("[AdminReportController] Rapor silindi: Fon='{}', ReportId={}", normalizedCode, reportId);
        return ResponseEntity.ok(new DeleteReportResponse(
                true,
                normalizedCode,
                reportId.toString(),
                "Rapor ve ilişkili portföy snapshot'ı başarıyla silindi."));
    }
}
