package com.fonmap.application.service.pdf;

import com.fonmap.application.service.pdf.dto.PdfPreviewResponse;
import com.fonmap.application.service.pdf.event.PdfReportImportedEvent;
import com.fonmap.application.service.pdf.exception.DuplicateReportForOtherFundException;
import com.fonmap.domain.entity.*;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.domain.enums.ReportStatus;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.parser.factory.PdfParserFactory;
import com.fonmap.infrastructure.parser.util.HoldingConsolidator;
import com.fonmap.infrastructure.parser.util.ReportQualityEvaluator;
import com.fonmap.infrastructure.repository.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * KAP portföy dağılım PDF dosyalarını ayrıştırır, SHA-256 tekillik ve finansal tutarlılık
 * denetimlerinden geçirir, 3 kademeli (ticker, ISIN, alias) enstrüman eşlemesiyle
 * {@code FundSnapshot} ve {@code Holding} kayıtlarını atomik olarak kalıcılaştırır.
 */
@Service
@Slf4j
public class PdfImportService {

    private final FundRepository fundRepository;
    private final FundReportRepository fundReportRepository;
    private final FundSnapshotRepository fundSnapshotRepository;
    private final HoldingRepository holdingRepository;
    private final InstrumentRepository instrumentRepository;
    private final InstrumentAliasRepository instrumentAliasRepository;
    private final PdfParserFactory pdfParserFactory;

    public PdfImportService(
            FundRepository fundRepository,
            FundReportRepository fundReportRepository,
            FundSnapshotRepository fundSnapshotRepository,
            HoldingRepository holdingRepository,
            InstrumentRepository instrumentRepository,
            InstrumentAliasRepository instrumentAliasRepository,
            PdfParserFactory pdfParserFactory) {
        this.fundRepository = fundRepository;
        this.fundReportRepository = fundReportRepository;
        this.fundSnapshotRepository = fundSnapshotRepository;
        this.holdingRepository = holdingRepository;
        this.instrumentRepository = instrumentRepository;
        this.instrumentAliasRepository = instrumentAliasRepository;
        this.pdfParserFactory = pdfParserFactory;
    }

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private Clock clock;

    private Clock effectiveClock() {
        return clock != null ? clock : Clock.system(ZoneId.of("Europe/Istanbul"));
    }

    public record PdfImportResult(FundSnapshot snapshot, boolean alreadyImported) {
    }

    public FundSnapshot importPdfReport(byte[] pdfContent,
            String fundCode,
            String pdfUrl,
            String sha256,
            LocalDateTime publishDate) throws Exception {
        return importPdfReportWithResult(pdfContent, fundCode, pdfUrl, sha256, publishDate, null).snapshot();
    }

    public PdfImportResult importPdfReportWithResult(byte[] pdfContent,
            String fundCode,
            String pdfUrl,
            String sha256,
            LocalDateTime publishDate) throws Exception {
        return importPdfReportWithResult(pdfContent, fundCode, pdfUrl, sha256, publishDate, null);
    }

    /**
     * PDF'i transaction dışında ayrıştırır ve ardından kısa bir DB transaction'ı ile kaydeder.
     */
    public PdfImportResult importPdfReportWithResult(byte[] pdfContent,
            String fundCode,
            String pdfUrl,
            String sha256,
            LocalDateTime publishDate,
            LocalDate kapDisclosurePeriodDate) throws Exception {

        if (pdfContent == null || pdfContent.length == 0) {
            throw new IllegalArgumentException("İçe aktarılacak PDF içeriği boş olamaz: " + fundCode);
        }
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz");
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        String effectiveSha = (sha256 != null && !sha256.isBlank()) ? sha256.trim() : computeSha256(pdfContent);
        log.info("[PdfImportService] PDF içe aktarma başlatıldı: Fon='{}', Boyut={} bayt, SHA256={}",
                normalizedCode, pdfContent.length, effectiveSha);

        Fund fund = fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Sistemde '" + normalizedCode + "' kodlu aktif bir fon bulunamadı!"));

        FundReport existingSameFundReport = checkExistingReportBySha(fund, effectiveSha);
        if (existingSameFundReport != null) {
            Optional<FundSnapshot> existingSnapshotOpt = fundSnapshotRepository.findByReportId(existingSameFundReport.getId());
            if (existingSnapshotOpt.isPresent()) {
                log.warn("[PdfImportService] Bu rapor (SHA256: {}) daha önce içe aktarılmış. Mevcut snapshot dönülüyor.",
                        effectiveSha);
                return new PdfImportResult(existingSnapshotOpt.get(), true);
            }
        }

        LocalDate kapPublishLocalDate = publishDate != null ? publishDate.toLocalDate() : null;
        ParsedPortfolioReportDto parsedReport = pdfParserFactory.parseWithFallback(
                pdfContent, normalizedCode, fund.getManager(), kapPublishLocalDate);

        return persistParsedReport(
                fund, normalizedCode, parsedReport, pdfUrl, effectiveSha,
                publishDate, kapDisclosurePeriodDate, existingSameFundReport);
    }

    /**
     * Önceden ayrıştırılmış raporu (çift parse yapmadan) veritabanına aktarır.
     */
    public PdfImportResult importParsedReport(ParsedPortfolioReportDto parsedReport,
            String fundCode,
            String pdfUrl,
            String sha256,
            LocalDateTime publishDate,
            LocalDate kapDisclosurePeriodDate) {

        if (parsedReport == null) {
            throw new IllegalStateException("Ayrıştırılmış portföy raporu boş olamaz: " + fundCode);
        }
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz");
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        String effectiveSha = (sha256 != null && !sha256.isBlank()) ? sha256.trim() : null;

        Fund fund = fundRepository.findByCode(normalizedCode)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Sistemde '" + normalizedCode + "' kodlu aktif bir fon bulunamadı!"));

        FundReport existingSameFundReport = effectiveSha != null
                ? checkExistingReportBySha(fund, effectiveSha)
                : null;
        if (existingSameFundReport != null) {
            Optional<FundSnapshot> existingSnapshotOpt = fundSnapshotRepository.findByReportId(existingSameFundReport.getId());
            if (existingSnapshotOpt.isPresent()) {
                return new PdfImportResult(existingSnapshotOpt.get(), true);
            }
        }

        return persistParsedReport(
                fund, normalizedCode, parsedReport, pdfUrl, effectiveSha,
                publishDate, kapDisclosurePeriodDate, existingSameFundReport);
    }

    private FundReport checkExistingReportBySha(Fund targetFund, String effectiveSha) {
        if (effectiveSha == null || effectiveSha.isBlank()) {
            return null;
        }
        Optional<FundReport> sameFund = fundReportRepository.findByFundIdAndPdfSha256(targetFund.getId(), effectiveSha);
        if (sameFund.isPresent()) {
            return sameFund.get();
        }
        List<FundReport> activeMatches = fundReportRepository.findActiveByPdfSha256(effectiveSha);
        if (activeMatches != null) {
            for (FundReport report : activeMatches) {
                if (report.getFund() != null
                        && !report.getFund().getCode().equalsIgnoreCase(targetFund.getCode())) {
                    throw new DuplicateReportForOtherFundException(
                            report.getFund().getCode(),
                            "Bu PDF dosyası sistemde zaten '" + report.getFund().getCode() + "' fonu için kayıtlıdır.");
                }
            }
        }
        return null;
    }

    private PdfImportResult persistParsedReport(
            Fund fund,
            String normalizedCode,
            ParsedPortfolioReportDto parsedReport,
            String pdfUrl,
            String effectiveSha,
            LocalDateTime publishDate,
            LocalDate kapDisclosurePeriodDate,
            FundReport reusableShaReport) {

        if (parsedReport == null || parsedReport.getHoldings() == null || parsedReport.getHoldings().isEmpty()) {
            throw new IllegalStateException(
                    "PDF ayrıştırıldı ancak fon portföyünde hiçbir varlık bulunamadı: " + normalizedCode);
        }
        if (parsedReport.getReportDate() == null && kapDisclosurePeriodDate != null) {
            log.info("[PdfImportService] PDF metninden tarih çıkmadı, KAP metadata dönem tarihi ({}) kullanılıyor: Fon='{}'",
                    kapDisclosurePeriodDate, normalizedCode);
            parsedReport.setReportDate(kapDisclosurePeriodDate);
        }
        if (parsedReport.getReportDate() == null) {
            throw new IllegalArgumentException(
                    "PDF ayrıştırıldı ancak fon portföy rapor tarihi tespit edilemedi: " + normalizedCode);
        }

        List<ParsedHoldingDto> validHoldingDtos = new ArrayList<>();
        for (ParsedHoldingDto itemDto : parsedReport.getHoldings()) {
            String ticker = itemDto.getTicker() != null ? itemDto.getTicker().trim().toUpperCase(Locale.ROOT) : "";
            if (HoldingConsolidator.INVALID_TICKERS.contains(ticker)) {
                log.warn("[PdfImportService] Ozet / sahte menkul kiymet satiri filtrelendi: '{}'", ticker);
                continue;
            }
            validHoldingDtos.add(itemDto);
        }
        if (validHoldingDtos.isEmpty()) {
            throw new IllegalStateException(
                    "PDF ayrıştırıldı ancak geçerli hiçbir portföy varlığı kalmadı: " + normalizedCode);
        }

        boolean isSuspicious = false;
        BigDecimal tnv = parsedReport.getTotalNetAssetValue();
        if (tnv == null || tnv.compareTo(BigDecimal.ZERO) <= 0) {
            BigDecimal sumTotalValue = validHoldingDtos.stream()
                    .filter(h -> h.getTotalValue() != null)
                    .map(ParsedHoldingDto::getTotalValue)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumTotalValue.compareTo(BigDecimal.ZERO) > 0) {
                tnv = sumTotalValue;
            } else {
                tnv = BigDecimal.ZERO;
                isSuspicious = true;
                log.warn("[PdfImportService] Fon '{}' için TNV belirlenemedi; snapshot şüpheli olarak işaretlendi.",
                        fund.getCode());
            }
        }

        ParsedPortfolioReportDto evaluatedReport = ParsedPortfolioReportDto.builder()
                .fundCode(normalizedCode)
                .reportDate(parsedReport.getReportDate())
                .totalNetAssetValue(tnv)
                .stockRatio(parsedReport.getStockRatio())
                .viopCashRatio(parsedReport.getViopCashRatio())
                .holdings(validHoldingDtos)
                .build();
        if (!isSuspicious) {
            isSuspicious = performSanityCheck(evaluatedReport);
        }

        BigDecimal effectiveStockRatio = parsedReport.getStockRatio();
        if (effectiveStockRatio == null || effectiveStockRatio.compareTo(BigDecimal.ZERO) == 0) {
            BigDecimal equitySum = validHoldingDtos.stream()
                    .filter(h -> (h.isEquity() || h.getAssetClassHint() == null
                            || h.getAssetClassHint() == AssetClass.EQUITY) && h.getWeightRatio() != null)
                    .map(ParsedHoldingDto::getWeightRatio)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (equitySum.compareTo(BigDecimal.ZERO) > 0) {
                effectiveStockRatio = equitySum;
            }
        }

        final BigDecimal finalTnv = tnv;
        final BigDecimal finalStockRatio = effectiveStockRatio != null
                ? effectiveStockRatio.setScale(4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        final BigDecimal finalViopRatio = parsedReport.getViopCashRatio() != null
                ? parsedReport.getViopCashRatio().setScale(4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        final boolean finalSuspicious = isSuspicious;
        final LocalDate finalReportDate = parsedReport.getReportDate();
        final String finalSha = (effectiveSha != null && !effectiveSha.isBlank())
                ? effectiveSha
                : "LOCAL_" + UUID.randomUUID();
        final LocalDateTime effectivePublishTime = publishDate != null ? publishDate : LocalDateTime.now(effectiveClock());

        java.util.function.Supplier<FundSnapshot> dbWriteAction = () -> {
            Optional<FundReport> reportOpt = fundReportRepository
                    .findByFundIdAndReportDateWithFund(fund.getId(), finalReportDate);

            FundReport fundReport = reportOpt.orElseGet(() -> {
                if (reusableShaReport != null) {
                    reusableShaReport.setReportDate(finalReportDate);
                    return reusableShaReport;
                }
                return FundReport.builder()
                        .fund(fund)
                        .reportDate(finalReportDate)
                        .publishDate(effectivePublishTime)
                        .pdfUrl((pdfUrl != null && !pdfUrl.isBlank()) ? pdfUrl : "LOCAL_UPLOAD")
                        .pdfSha256(finalSha)
                        .status(ReportStatus.PARSED)
                        .build();
            });

            fundReport.setStatus(ReportStatus.PARSED);
            if (pdfUrl != null && !pdfUrl.isBlank()) {
                fundReport.setPdfUrl(pdfUrl);
            }
            if (effectiveSha != null && !effectiveSha.isBlank()) {
                fundReport.setPdfSha256(effectiveSha);
            }
            if (publishDate != null) {
                fundReport.setPublishDate(publishDate);
            }
            fundReport = fundReportRepository.save(fundReport);

            Optional<FundSnapshot> existingSnapshotOpt = fundSnapshotRepository.findByReportId(fundReport.getId());
            FundSnapshot snapshot;
            if (existingSnapshotOpt.isPresent()) {
                snapshot = existingSnapshotOpt.get();
                holdingRepository.deleteBySnapshotId(snapshot.getId());
            } else {
                snapshot = new FundSnapshot();
            }

            snapshot.setFund(fund);
            snapshot.setReport(fundReport);
            snapshot.setSnapshotDate(finalReportDate);
            snapshot.setTotalNetAssetValue(finalTnv);
            snapshot.setStockRatio(finalStockRatio);
            snapshot.setViopCashRatio(finalViopRatio);
            snapshot.setIsSuspicious(finalSuspicious);

            snapshot = fundSnapshotRepository.save(snapshot);

            List<Holding> holdingsToSave = new ArrayList<>(validHoldingDtos.size());
            for (ParsedHoldingDto itemDto : validHoldingDtos) {
                Instrument instrument = resolveOrCreateInstrument(itemDto);
                BigDecimal weightRatio = itemDto.getWeightRatio() != null
                        ? itemDto.getWeightRatio().setScale(4, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;

                holdingsToSave.add(Holding.builder()
                        .snapshot(snapshot)
                        .instrument(instrument)
                        .nominalAmount(itemDto.getNominalAmount())
                        .unitCost(itemDto.getUnitCost())
                        .reportPrice(itemDto.getReportPrice())
                        .totalValue(itemDto.getTotalValue() != null ? itemDto.getTotalValue() : BigDecimal.ZERO)
                        .weightRatio(weightRatio)
                        .isShort(itemDto.getIsShort() != null && itemDto.getIsShort())
                        .build());
            }

            holdingRepository.saveAll(holdingsToSave);

            log.info("[PdfImportService] Başarıyla tamamlandı: Fon='{}', Tarih={}, Toplam TNV={}, Kaydedilen Holding={}",
                    normalizedCode, snapshot.getSnapshotDate(), snapshot.getTotalNetAssetValue(), holdingsToSave.size());

            if (eventPublisher != null) {
                eventPublisher.publishEvent(new PdfReportImportedEvent(snapshot.getId(), normalizedCode));
            }
            return snapshot;
        };

        FundSnapshot savedSnapshot = transactionManager != null
                ? new TransactionTemplate(transactionManager).execute(status -> dbWriteAction.get())
                : dbWriteAction.get();

        return new PdfImportResult(savedSnapshot, false);
    }

    /**
     * Kolaylık metodu: URL ve SHA-256 olmadan yerel dosyaları içe aktarırken kullanılır.
     */
    public FundSnapshot importPdfReport(byte[] pdfContent, String fundCode) throws Exception {
        return importPdfReport(pdfContent, fundCode, null, null, null);
    }

    /**
     * Varlığı sırasıyla ticker, ISIN ve alias sözlüğü üzerinden eşler; eşleşmezse yeni enstrüman ve onaysız alias oluşturur.
     */
    private Instrument resolveOrCreateInstrument(ParsedHoldingDto item) {
        String ticker = item.getTicker() != null ? truncate(item.getTicker().trim().toUpperCase(Locale.ROOT), 20) : null;
        String isin = (item.getIsinCode() != null && !item.getIsinCode().isBlank())
                ? truncate(item.getIsinCode().trim().toUpperCase(Locale.ROOT), 12)
                : null;
        String cleanRawName = (item.getSecurityName() != null && !item.getSecurityName().isBlank())
                ? truncate(item.getSecurityName().trim(), 255)
                : null;

        if (ticker != null && !ticker.isBlank()) {
            Optional<Instrument> byTicker = instrumentRepository.findByTicker(ticker);
            if (byTicker.isPresent()) {
                return byTicker.get();
            }
        }

        if (isin != null) {
            Optional<Instrument> byIsin = instrumentRepository.findByIsinCode(isin);
            if (byIsin.isPresent()) {
                return byIsin.get();
            }
        }

        if (cleanRawName != null) {
            Optional<InstrumentAlias> byAlias = instrumentAliasRepository.findByRawNameWithInstrument(cleanRawName);
            if (byAlias.isPresent() && byAlias.get().getInstrument() != null) {
                return byAlias.get().getInstrument();
            }
        }

        String effectiveTicker = (ticker != null && !ticker.isBlank())
                ? ticker
                : (isin != null ? isin : "UNK_" + UUID.randomUUID().toString().substring(0, 6));

        AssetClass assetClass = item.getAssetClassHint() != null ? item.getAssetClassHint() : AssetClass.EQUITY;

        Instrument newInstrument = Instrument.builder()
                .ticker(truncate(effectiveTicker, 20))
                .isinCode(isin)
                .title(cleanRawName != null ? cleanRawName : effectiveTicker)
                .assetClass(assetClass)
                .currency("TRY")
                .build();

        newInstrument = instrumentRepository.save(newInstrument);
        log.info("[PdfImportService] Yeni enstrüman kataloğa eklendi: Ticker='{}', ISIN='{}', Varlık Sınıfı='{}'",
                effectiveTicker, isin, assetClass);

        if (cleanRawName != null && instrumentAliasRepository.findByRawNameWithInstrument(cleanRawName).isEmpty()) {
            InstrumentAlias alias = InstrumentAlias.builder()
                    .rawName(cleanRawName)
                    .instrument(newInstrument)
                    .isApproved(false)
                    .matchConfidence(new BigDecimal("0.85"))
                    .build();
            instrumentAliasRepository.save(alias);
        }

        return newInstrument;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private static String computeSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(data != null ? data : new byte[0]);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hashBytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algoritması JVM'de bulunamadı", e);
        }
    }

    private boolean performSanityCheck(ParsedPortfolioReportDto report) {
        return ReportQualityEvaluator.isSuspicious(report);
    }

    public ParsedPortfolioReportDto parsePortfolioReport(byte[] pdfContent, String fundCode) throws Exception {
        return parsePortfolioReport(pdfContent, fundCode, null);
    }

    public ParsedPortfolioReportDto parsePortfolioReport(byte[] pdfContent, String fundCode, LocalDate kapPublishDate) throws Exception {
        if (pdfContent == null || pdfContent.length == 0) {
            throw new IllegalArgumentException("Ayrıştırılacak PDF içeriği boş olamaz: " + fundCode);
        }
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz");
        }
        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        Optional<Fund> fundOpt = fundRepository.findByCode(normalizedCode);
        String manager = fundOpt.map(Fund::getManager).orElse(null);
        return pdfParserFactory.parseWithFallback(pdfContent, normalizedCode, manager, kapPublishDate);
    }

    public PdfPreviewResponse previewPdfReport(byte[] pdfContent, String fundCode) throws Exception {
        return previewPdfReport(pdfContent, fundCode, null);
    }

    /**
     * PDF'i veritabanına yazmadan ayrıştırır; varlık kırılımı ve tutarlılık kontrolleriyle önizleme yanıtı üretir.
     */
    public PdfPreviewResponse previewPdfReport(byte[] pdfContent, String fundCode, LocalDate kapPublishDate) throws Exception {
        if (pdfContent == null || pdfContent.length == 0) {
            throw new IllegalArgumentException("Önizleme yapılacak PDF içeriği boş olamaz: " + fundCode);
        }
        if (fundCode == null || fundCode.isBlank()) {
            throw new IllegalArgumentException("Fon kodu boş olamaz");
        }

        String normalizedCode = fundCode.trim().toUpperCase(Locale.ROOT);
        log.info("[PdfImportService] [DRY_RUN] PDF önizleme başlatıldı: Fon='{}', Boyut={} bayt",
                normalizedCode, pdfContent.length);

        Optional<Fund> fundOpt = fundRepository.findByCode(normalizedCode);
        String manager = fundOpt.map(Fund::getManager).orElse(null);
        String fundTitle = fundOpt.map(Fund::getTitle).orElse(normalizedCode);

        ParsedPortfolioReportDto parsedReport = pdfParserFactory.parseWithFallback(
                pdfContent, normalizedCode, manager, kapPublishDate);

        if (parsedReport == null || parsedReport.getHoldings() == null || parsedReport.getHoldings().isEmpty()) {
            throw new IllegalStateException(
                    "PDF ayrıştırıldı ancak portföyde hiçbir varlık bulunamadı: " + normalizedCode);
        }

        int eqCount = 0, viopCount = 0, depCount = 0, bondCount = 0, otherCount = 0;
        BigDecimal eqWeight = BigDecimal.ZERO;
        BigDecimal viopWeight = BigDecimal.ZERO;
        BigDecimal depWeight = BigDecimal.ZERO;
        BigDecimal bondWeight = BigDecimal.ZERO;
        BigDecimal otherWeight = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;

        List<PdfPreviewResponse.HoldingPreviewItemDto> holdingItems = new ArrayList<>();

        for (ParsedHoldingDto h : parsedReport.getHoldings()) {
            BigDecimal w = h.getWeightRatio() != null ? h.getWeightRatio() : BigDecimal.ZERO;
            totalWeight = totalWeight.add(w);
            BigDecimal wPct = w.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);

            AssetClass ac = h.getAssetClassHint() != null ? h.getAssetClassHint() : AssetClass.EQUITY;
            if (ac == AssetClass.EQUITY) {
                eqCount++;
                eqWeight = eqWeight.add(w);
            } else if (ac == AssetClass.VIOP) {
                viopCount++;
                viopWeight = viopWeight.add(w);
            } else if (ac == AssetClass.DEPOSIT) {
                depCount++;
                depWeight = depWeight.add(w);
            } else if (ac == AssetClass.BOND) {
                bondCount++;
                bondWeight = bondWeight.add(w);
            } else {
                otherCount++;
                otherWeight = otherWeight.add(w);
            }

            holdingItems.add(PdfPreviewResponse.HoldingPreviewItemDto.builder()
                    .ticker(h.getTicker())
                    .securityName(h.getSecurityName() != null ? h.getSecurityName() : h.getTicker())
                    .isinCode(h.getIsinCode())
                    .assetClass(ac)
                    .weightPercentage(wPct)
                    .nominalAmount(h.getNominalAmount())
                    .reportPrice(h.getReportPrice())
                    .totalValue(h.getTotalValue())
                    .isShort(h.getIsShort())
                    .build());
        }

        BigDecimal totalWeightPct = totalWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal declaredStockPct = (parsedReport.getStockRatio() != null
                && parsedReport.getStockRatio().compareTo(BigDecimal.ZERO) > 0)
                        ? parsedReport.getStockRatio().multiply(BigDecimal.valueOf(100)).setScale(2,
                                RoundingMode.HALF_UP)
                        : null;
        BigDecimal declaredViopPct = (parsedReport.getViopCashRatio() != null
                && parsedReport.getViopCashRatio().compareTo(BigDecimal.ZERO) > 0)
                        ? parsedReport.getViopCashRatio().multiply(BigDecimal.valueOf(100)).setScale(2,
                                RoundingMode.HALF_UP)
                        : null;

        boolean sanityPassed = true;
        String sanityMessage = "Veri bütünlüğü doğrulandı. Portföy güvenle içe aktarılabilir.";

        if (parsedReport.getReportDate() == null) {
            sanityPassed = false;
            sanityMessage = "UYARI: PDF içinden rapor dönemi tarihi tespit edilemedi. İçe aktarma engellenecektir.";
        } else if (!ReportQualityEvaluator.hasMinimumHoldings(parsedReport) || totalWeight.compareTo(new BigDecimal("0.60")) < 0) {
            sanityPassed = false;
            sanityMessage = String.format(
                    "DİKKAT: Toplam portföy ağırlığı (%%%s) çok düşük! Tablodan eksik satır okunmuş olabilir.",
                    totalWeightPct);
        } else if (declaredStockPct != null) {
            BigDecimal readStockPct = eqWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal diff = readStockPct.subtract(declaredStockPct).abs();
            if (diff.compareTo(new BigDecimal("7.0")) > 0) {
                if (declaredStockPct.compareTo(new BigDecimal("5.0")) < 0 && readStockPct.compareTo(new BigDecimal("50.0")) > 0) {
                    declaredStockPct = null; // Başlıktan yanlışlıkla okunan pay birim fiyatını filtrele
                } else {
                    sanityPassed = false;
                    sanityMessage = String.format(
                            "UYARI: Tablodan okunan hisse ağırlığı (%%%s) ile yasal beyan edilen oran (%%%s) arasında %%7'den fazla fark var!",
                            readStockPct, declaredStockPct);
                }
            }
        }

        PdfPreviewResponse.AssetBreakdownDto breakdown = PdfPreviewResponse.AssetBreakdownDto.builder()
                .equity(PdfPreviewResponse.CategorySummary.builder()
                        .count(eqCount)
                        .weightPercentage(eqWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP))
                        .description("BIST Hisse Senetleri")
                        .build())
                .viop(PdfPreviewResponse.CategorySummary.builder()
                        .count(viopCount)
                        .weightPercentage(
                                viopWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP))
                        .description("VİOP Vadeli İşlem Kontratları")
                        .build())
                .depositAndRepo(PdfPreviewResponse.CategorySummary.builder()
                        .count(depCount)
                        .weightPercentage(depWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP))
                        .description("Ters Repo / Takasbank Para Piyasası (BPP)")
                        .build())
                .bond(PdfPreviewResponse.CategorySummary.builder()
                        .count(bondCount)
                        .weightPercentage(
                                bondWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP))
                        .description("Devlet / Özel Sektör Tahvili ve Bonoları")
                        .build())
                .other(PdfPreviewResponse.CategorySummary.builder()
                        .count(otherCount)
                        .weightPercentage(
                                otherWeight.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP))
                        .description("Diğer Menkul Kıymetler")
                        .build())
                .build();

        BigDecimal previewTnv = parsedReport.getTotalNetAssetValue();
        if (previewTnv == null || previewTnv.compareTo(BigDecimal.ZERO) <= 0) {
            BigDecimal sumTotalValue = parsedReport.getHoldings().stream()
                    .filter(h -> h.getTotalValue() != null)
                    .map(ParsedHoldingDto::getTotalValue)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumTotalValue.compareTo(BigDecimal.ZERO) > 0) {
                previewTnv = sumTotalValue;
            }
        }

        return PdfPreviewResponse.builder()
                .fundCode(normalizedCode)
                .fundTitle(fundTitle)
                .reportDate(parsedReport.getReportDate())
                .totalNetAssetValue(previewTnv)
                .detectedParserStrategy(
                        parsedReport.getParserStrategyName() != null ? parsedReport.getParserStrategyName()
                                : "Otomatik Çoklu Ayrıştırıcı (Cascade)")
                .totalItemsCount(holdingItems.size())
                .totalPortfolioWeight(totalWeightPct)
                .stockRatioDeclared(declaredStockPct)
                .viopCashRatioDeclared(declaredViopPct)
                .sanityCheckPassed(sanityPassed)
                .sanityCheckMessage(sanityMessage)
                .assetBreakdown(breakdown)
                .holdings(holdingItems)
                .build();
    }
}
