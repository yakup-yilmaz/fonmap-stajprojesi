package com.fonmap.infrastructure.parser;

import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.parser.factory.PdfParserFactory;
import com.fonmap.infrastructure.parser.strategy.AtlasPdfParser;
import com.fonmap.infrastructure.parser.strategy.GenericVerticalPdfParser;
import com.fonmap.infrastructure.parser.strategy.IsPortfoyPdfParser;
import com.fonmap.infrastructure.parser.strategy.PdfParserStrategy;
import com.fonmap.infrastructure.parser.strategy.SpkLandscapePdfParser;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PdfParserIntegrationTest {

    private PdfParserFactory parserFactory;

    @BeforeEach
    void setUp() {
        List<PdfParserStrategy> strategies = List.of(
                new IsPortfoyPdfParser(),
                new SpkLandscapePdfParser(),
                new AtlasPdfParser(),
                new GenericVerticalPdfParser()
        );
        parserFactory = new PdfParserFactory(strategies);
    }

    @Test
    @DisplayName("1. Factory registers all 4 ordered strategies")
    void testFactoryRegistration() {
        assertEquals(4, parserFactory.getStrategyCount());
        List<String> strategyNames = parserFactory.getAvailableStrategies();
        assertEquals(List.of(
                IsPortfoyPdfParser.STRATEGY_NAME,
                SpkLandscapePdfParser.STRATEGY_NAME,
                AtlasPdfParser.STRATEGY_NAME,
                GenericVerticalPdfParser.STRATEGY_NAME
        ), strategyNames);
    }

    @Test
    @Tag("integration")
    @DisplayName("2. Dynamic sniffing routes TI2 (Is Portfoy SPK format) to SPK_LANDSCAPE_STRATEGY")
    void testDynamicSniffingForTi2AndTte() throws Exception {
        Path ti2Path = resolveSample("TI2_2026_09.pdf");
        Assumptions.assumeTrue(ti2Path != null, "samples/ klasoru bulunamadi; yerel PDF testi atlaniyor.");

        byte[] ti2Bytes = Files.readAllBytes(ti2Path);
        PdfParserStrategy strategy = parserFactory.getParser("TI2", "İŞ PORTFÖY YÖNETİMİ A.Ş.", ti2Bytes);
        assertEquals(SpkLandscapePdfParser.STRATEGY_NAME, strategy.getStrategyName());

        IsPortfoyPdfParser isParser = new IsPortfoyPdfParser();
        String portraitSampleWith25Digits = "IS PORTFOY PORTFOY DEGERI TABLOSU 8010051750011882023290060 115.500000 3,867,888.50";
        assertTrue(isParser.sniffScore(new byte[0], portraitSampleWith25Digits, true) >= 150);

        String atlasSample = "ATLAS PORTFOY DAGILIM RAPORU IHRAC NOMINAL 31,981,435.00";
        assertTrue(new AtlasPdfParser().sniffScore(new byte[0], atlasSample, false) >= 150);
    }

    @Test
    @Tag("integration")
    @DisplayName("3. Full 12-PDF Regression Suite: dates, strategies, weights, consolidation, and ICZ speed")
    void testAllTwelveSamplePdfs() throws Exception {
        Assumptions.assumeTrue(resolveSample("THF_2026_08.pdf") != null,
                "samples/ klasoru bulunamadi; 12 PDF regresyon testi atlaniyor.");

        record SampleExpectation(
                String fileName,
                String fundCode,
                LocalDate expectedDate,
                String expectedStrategy,
                BigDecimal minWeight,
                BigDecimal maxWeight
        ) {
        }

        List<SampleExpectation> expectations = List.of(
                new SampleExpectation("BDY_2026.09.pdf", "BDY", LocalDate.of(2026, 9, 30), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.25")),
                new SampleExpectation("DFI_2026_09.pdf", "DFI", LocalDate.of(2026, 9, 30), AtlasPdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("DOH_2026_08.pdf", "DOH", LocalDate.of(2026, 8, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.40")),
                new SampleExpectation("ICZ_2026.09.pdf", "ICZ", LocalDate.of(2026, 9, 30), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("KHA_2026_08.pdf", "KHA", LocalDate.of(2026, 8, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.30")),
                new SampleExpectation("THF_2026_07.pdf", "THF", LocalDate.of(2026, 7, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("THF_2026_08.pdf", "THF", LocalDate.of(2026, 8, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.50")),
                new SampleExpectation("TI2_2026_09.pdf", "TI2", LocalDate.of(2026, 9, 30), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.35")),
                new SampleExpectation("TLY_2026_08.pdf", "TLY", LocalDate.of(2026, 8, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.25")),
                new SampleExpectation("TMV_2026_08.pdf", "TMV", LocalDate.of(2026, 8, 31), SpkLandscapePdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("TTE_2026_07.pdf", "TTE", LocalDate.of(2026, 7, 31), IsPortfoyPdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("TTE_2026_08.pdf", "TTE", LocalDate.of(2026, 8, 31), IsPortfoyPdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15")),
                new SampleExpectation("TTE_2026_09.pdf", "TTE", LocalDate.of(2026, 9, 30), IsPortfoyPdfParser.STRATEGY_NAME, new BigDecimal("0.85"), new BigDecimal("1.15"))
        );

        System.out.println("\n=== 13-PDF REGRESSION VERIFICATION TABLE ===");
        List<String> failures = new java.util.ArrayList<>();
        for (SampleExpectation exp : expectations) {
            Path path = resolveSample(exp.fileName());
            assertNotNull(path, "Ornek dosya bulunamadi: " + exp.fileName());
            byte[] bytes = Files.readAllBytes(path);

            long t0 = System.currentTimeMillis();
            ParsedPortfolioReportDto report = parserFactory.parseWithFallback(bytes, exp.fundCode(), null);
            long elapsedMs = System.currentTimeMillis() - t0;

            BigDecimal totalWeight = report.calculateTotalWeight();
            System.out.printf("FILE=%-16s | STR=%-22s | DATE=%s | COUNT=%3d | WEIGHT=%6.2f%% | TIME=%4dms%n",
                    exp.fileName(),
                    report.getParserStrategyName(),
                    report.getReportDate(),
                    report.getHoldings().size(),
                    totalWeight.multiply(BigDecimal.valueOf(100)),
                    elapsedMs);

            if (!exp.expectedStrategy().equals(report.getParserStrategyName())) {
                failures.add(exp.fileName() + " strategy expected=" + exp.expectedStrategy() + " actual=" + report.getParserStrategyName());
            }
            if (!exp.expectedDate().equals(report.getReportDate())) {
                failures.add(exp.fileName() + " date expected=" + exp.expectedDate() + " actual=" + report.getReportDate());
            }
            if (report.getTotalNetAssetValue() == null || report.getTotalNetAssetValue().compareTo(BigDecimal.ZERO) <= 0) {
                failures.add(exp.fileName() + " TNV invalid: " + report.getTotalNetAssetValue());
            }
            if (!com.fonmap.infrastructure.parser.util.ReportQualityEvaluator.isStrictValid(report)) {
                failures.add(exp.fileName() + " failed ReportQualityEvaluator.isStrictValid");
            }
            if (totalWeight.compareTo(exp.minWeight()) < 0 || totalWeight.compareTo(exp.maxWeight()) > 0) {
                failures.add(exp.fileName() + " weight out of range: " + totalWeight);
            }

            if ("ICZ_2026.09.pdf".equals(exp.fileName()) && elapsedMs >= 2000) {
                failures.add("ICZ parse too slow: " + elapsedMs + "ms");
            }

            if ("TTE_2026_09.pdf".equals(exp.fileName())) {
                Set<String> seenKeys = new HashSet<>();
                BigDecimal aselsWeight = null;
                for (ParsedHoldingDto h : report.getHoldings()) {
                    if (!seenKeys.add(h.getTicker() + "|" + h.getAssetClassHint())) {
                        failures.add("TTE duplicate holding: " + h.getTicker());
                    }
                    if ("ASELS".equals(h.getTicker())) {
                        aselsWeight = h.getWeightRatio();
                    }
                }
                if (aselsWeight == null || aselsWeight.compareTo(new BigDecimal("0.18")) < 0
                        || aselsWeight.compareTo(new BigDecimal("0.22")) > 0) {
                    failures.add("TTE ASELS weight expected ~0.1970, got=" + aselsWeight);
                }
            }

            if ("BDY_2026.09.pdf".equals(exp.fileName())) {
                boolean hasPolho = report.getHoldings().stream().anyMatch(h -> "POLHO".equals(h.getTicker()));
                boolean hasYeotk = report.getHoldings().stream().anyMatch(h -> "YEOTK".equals(h.getTicker()));
                boolean hasDeposit = report.getHoldings().stream().anyMatch(h -> h.getAssetClassHint() == AssetClass.DEPOSIT);
                if (hasPolho) failures.add("BDY POLHO should be netted out");
                if (hasYeotk) failures.add("BDY YEOTK should be netted out");
                if (!hasDeposit) failures.add("BDY should have DEPOSIT");
            }

            if ("DFI_2026_09.pdf".equals(exp.fileName())) {
                boolean hasMevduat = report.getHoldings().stream()
                        .anyMatch(h -> "MEVDUAT".equals(h.getTicker()) && h.getAssetClassHint() == AssetClass.DEPOSIT);
                if (!hasMevduat) failures.add("DFI should have MEVDUAT DEPOSIT");
            }
        }
        assertTrue(failures.isEmpty(), "Regresyon hatalari:\n" + String.join("\n", failures));
    }

    private Path resolveSample(String fileName) {
        List<Path> candidates = List.of(
                Path.of("samples", fileName),
                Path.of("..", "samples", fileName),
                Path.of("..", "..", "samples", fileName)
        );
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }
}
