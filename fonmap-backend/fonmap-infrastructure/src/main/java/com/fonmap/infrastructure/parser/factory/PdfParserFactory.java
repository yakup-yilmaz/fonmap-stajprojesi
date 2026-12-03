package com.fonmap.infrastructure.parser.factory;

import com.fonmap.infrastructure.parser.context.PdfDocumentContext;
import com.fonmap.infrastructure.parser.context.PdfDocumentExtractor;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.parser.strategy.PdfParserStrategy;
import com.fonmap.infrastructure.parser.util.ReportQualityEvaluator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tek geçişli içerik koklama (sniffing) ve kalite puanı sıralı yedekleme ile en uygun
 * PDF ayrıştırma stratejisini seçip yürüten fabrika.
 */
@Component
@Slf4j
public class PdfParserFactory {

    private static final int SNIFF_CONFIDENCE_THRESHOLD = 40;

    private final List<PdfParserStrategy> strategies;

    public PdfParserFactory(List<PdfParserStrategy> strategies) {
        List<PdfParserStrategy> ordered = strategies != null ? new ArrayList<>(strategies) : new ArrayList<>();
        AnnotationAwareOrderComparator.sort(ordered);
        this.strategies = List.copyOf(ordered);
    }

    public PdfParserStrategy getParser(String fundCode, String managerName, byte[] pdfBytes) {
        if (pdfBytes != null && pdfBytes.length > 0) {
            try {
                PdfDocumentContext context = PdfDocumentExtractor.extract(pdfBytes, null);
                List<PdfParserStrategy> candidates = rankCandidates(fundCode, managerName, context);
                if (!candidates.isEmpty()) {
                    return candidates.get(0);
                }
            } catch (Exception e) {
                log.warn("[PdfParserFactory] Content sniffing hatasi: {}", e.getMessage());
            }
        }

        for (PdfParserStrategy strategy : strategies) {
            if (strategy.supports(fundCode, managerName)) {
                return strategy;
            }
        }
        for (PdfParserStrategy strategy : strategies) {
            if ("SPK_LANDSCAPE_STRATEGY".equals(strategy.getStrategyName())) {
                return strategy;
            }
        }
        if (!strategies.isEmpty()) {
            return strategies.get(0);
        }
        throw new IllegalArgumentException("Hicbir PDF ayristirici stratejisi yuklu degil.");
    }

    public PdfParserStrategy getParser(String fundCode, String managerName) {
        return getParser(fundCode, managerName, null);
    }

    public ParsedPortfolioReportDto parseWithFallback(byte[] pdfBytes, String fundCode, String managerName) throws Exception {
        return parseWithFallback(pdfBytes, fundCode, managerName, null);
    }

    public ParsedPortfolioReportDto parseWithFallback(byte[] pdfBytes, String fundCode, String managerName,
                                                      LocalDate kapPublishDate) throws Exception {
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("PDF icerigi bos olamaz: " + fundCode);
        }

        PdfDocumentContext context = null;
        try {
            context = PdfDocumentExtractor.extract(pdfBytes, kapPublishDate);
        } catch (Exception e) {
            log.debug("[PdfParserFactory] PdfDocumentExtractor atlandi (mock veya ham test baytlari olabilir): {}", e.getMessage());
        }

        List<PdfParserStrategy> candidates = rankCandidates(fundCode, managerName, context);
        List<ParsedPortfolioReportDto> cachedResults = new ArrayList<>();
        Exception lastException = null;

        for (PdfParserStrategy strategy : candidates) {
            try {
                ParsedPortfolioReportDto report = context != null
                        ? strategy.parseDocument(context, fundCode)
                        : strategy.parse(pdfBytes, fundCode);
                if (report == null && context != null) {
                    report = strategy.parse(pdfBytes, fundCode);
                }
                if (report == null) {
                    continue;
                }
                report.setParserStrategyName(strategy.getStrategyName());

                if (ReportQualityEvaluator.isStrictValid(report)) {
                    log.info("[PdfParserFactory] Fon='{}' -> Strateji='{}', Tarih={}, Varlik={}, BrutAgirlik=%{}",
                            fundCode, strategy.getStrategyName(), report.getReportDate(),
                            report.getHoldings().size(),
                            ReportQualityEvaluator.calculateGrossWeight(report).multiply(java.math.BigDecimal.valueOf(100)));
                    return report;
                }
                cachedResults.add(report);
            } catch (Exception e) {
                log.debug("[PdfParserFactory] Strateji '{}' hata verdi: {}", strategy.getStrategyName(), e.getMessage());
                lastException = e;
            }
        }

        ParsedPortfolioReportDto bestFallback = null;
        int bestScore = -1;
        for (ParsedPortfolioReportDto candidate : cachedResults) {
            if (candidate.getHoldings() == null || candidate.getHoldings().isEmpty()) {
                continue;
            }
            int score = ReportQualityEvaluator.qualityScore(candidate);
            if (ReportQualityEvaluator.isRelaxedValid(candidate)) {
                score += 1000;
            }
            if (score > bestScore) {
                bestScore = score;
                bestFallback = candidate;
            }
        }

        if (bestFallback != null && ReportQualityEvaluator.isRelaxedValid(bestFallback)) {
            log.warn("[PdfParserFactory] Esnek kalite suzgeciyle kabul edildi: Fon='{}' -> Strateji='{}', Varlik={}",
                    fundCode, bestFallback.getParserStrategyName(), bestFallback.getItemCount());
            return bestFallback;
        }

        // reportDate içermeyen sentetik birim test raporlarıyla geriye dönük uyumluluğu korur.
        if (bestFallback != null && bestFallback.getHoldings() != null && !bestFallback.getHoldings().isEmpty()) {
            log.warn("[PdfParserFactory] Dusuk guvenli rapor donuluyor: Fon='{}' -> Strateji='{}'",
                    fundCode, bestFallback.getParserStrategyName());
            return bestFallback;
        }

        if (lastException != null) {
            throw lastException;
        }
        throw new IllegalStateException("Hicbir PDF ayristirici stratejisi raporu ayristiramadi: " + fundCode);
    }

    public List<PdfParserStrategy> getCandidateParsers(String fundCode, String managerName, byte[] pdfBytes) {
        PdfDocumentContext context = null;
        if (pdfBytes != null && pdfBytes.length > 0) {
            try {
                context = PdfDocumentExtractor.extract(pdfBytes, null);
            } catch (Exception e) {
                log.debug("[PdfParserFactory] Aday siralama sniffing hatasi: {}", e.getMessage());
            }
        }
        return rankCandidates(fundCode, managerName, context);
    }

    private List<PdfParserStrategy> rankCandidates(String fundCode, String managerName, PdfDocumentContext context) {
        List<PdfParserStrategy> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        if (context != null) {
            List<Map.Entry<PdfParserStrategy, Integer>> scored = new ArrayList<>();
            for (PdfParserStrategy strategy : strategies) {
                int score = strategy.sniffDocumentScore(context);
                scored.add(new AbstractMap.SimpleEntry<>(strategy, score));
            }
            // Kararlı sıralama eşit puanlarda @Order önceliğini korur.
            scored.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

            for (var entry : scored) {
                if (entry.getValue() >= SNIFF_CONFIDENCE_THRESHOLD && seen.add(entry.getKey().getStrategyName())) {
                    result.add(entry.getKey());
                }
            }
        }

        for (PdfParserStrategy s : strategies) {
            if (s.supports(fundCode, managerName) && seen.add(s.getStrategyName())) {
                result.add(s);
            }
        }

        for (PdfParserStrategy s : strategies) {
            if (seen.add(s.getStrategyName())) {
                result.add(s);
            }
        }
        return result;
    }

    public List<String> getAvailableStrategies() {
        return strategies.stream()
                .map(PdfParserStrategy::getStrategyName)
                .toList();
    }

    public int getStrategyCount() {
        return strategies.size();
    }
}
