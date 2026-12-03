package com.fonmap.infrastructure.parser.util;

import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.parser.context.NumberLocale;
import com.fonmap.infrastructure.parser.context.PdfDocumentContext;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReportDateExtractorTest {

    @Test
    void singleLetterE_disambiguatesSeptemberVsOctoberByPrintDateAndKapDate() {
        PdfDocumentContext sepContext = buildContext(
                List.of("IS PORTFOY BIST TEKNOLOJI FONU", "E-2026", "F-)Fonun Kurulus Tarihi 07 Subat 2001"),
                LocalDate.of(2026, 10, 2),
                null
        );
        assertEquals(LocalDate.of(2026, 9, 30), ReportDateExtractor.extract(sepContext));

        PdfDocumentContext octByPrint = buildContext(
                List.of("IS PORTFOY BIST TEKNOLOJI FONU", "E-2026", "F-)Fonun Kurulus Tarihi 07 Subat 2001"),
                LocalDate.of(2026, 11, 3),
                null
        );
        assertEquals(LocalDate.of(2026, 10, 31), ReportDateExtractor.extract(octByPrint));

        PdfDocumentContext octByKapPublish = buildContext(
                List.of("IS PORTFOY BIST TEKNOLOJI FONU", "E-2026", "F-)Fonun Kurulus Tarihi 07 Subat 2001"),
                null,
                LocalDate.of(2026, 11, 4)
        );
        assertEquals(LocalDate.of(2026, 10, 31), ReportDateExtractor.extract(octByKapPublish));
    }

    @Test
    void singleLetterA_disambiguatesAugustVsDecember() {
        PdfDocumentContext augContext = buildContext(
                List.of("IS PORTFOY FONU", "A-2026"),
                LocalDate.of(2026, 9, 1),
                null
        );
        assertEquals(LocalDate.of(2026, 8, 31), ReportDateExtractor.extract(augContext));

        PdfDocumentContext decContext = buildContext(
                List.of("IS PORTFOY FONU", "A-2026"),
                LocalDate.of(2027, 1, 4),
                null
        );
        assertEquals(LocalDate.of(2026, 12, 31), ReportDateExtractor.extract(decContext));
    }

    @Test
    void singleLetterK_resolvesNovember_andFundCodesDoNotTriggerFalseMonth() {
        PdfDocumentContext novContext = buildContext(
                List.of("IS PORTFOY FONU", "K-2026"),
                LocalDate.of(2026, 12, 2),
                null
        );
        assertEquals(LocalDate.of(2026, 11, 30), ReportDateExtractor.extract(novContext));

        PdfDocumentContext khaHeaderContext = buildContext(
                List.of("KHA-2026 PORTFOY DAGILIM RAPORU", "KASIM 2026"),
                null,
                null
        );
        assertEquals(LocalDate.of(2026, 11, 30), ReportDateExtractor.extract(khaHeaderContext));
    }

    @Test
    void rangeLinesAndTurkishMixedCaseHeadersPickEndDate() {
        PdfDocumentContext rangeDateContext = buildContext(
                List.of("I-FONU TANITICI BILGILER", "Rapor Tarihi: 01.10.2026 - 31.10.2026"),
                null,
                null
        );
        assertEquals(LocalDate.of(2026, 10, 31), ReportDateExtractor.extract(rangeDateContext));

        PdfDocumentContext monthRangeContext = buildContext(
                List.of("OCAK - EKİM 2026 DÖNEMİ"),
                null,
                null
        );
        assertEquals(LocalDate.of(2026, 10, 31), ReportDateExtractor.extract(monthRangeContext));
    }

    @Test
    void foundingDateIsNeverPickedAsReportDate() {
        PdfDocumentContext onlyFounding = buildContext(
                List.of("I-FONU TANITICI BILGILER", "F-)Fonun Kuruluş Tarihi 25 Nisan 2024"),
                null,
                null
        );
        assertNull(ReportDateExtractor.extract(onlyFounding));
    }

    @Test
    void holdingConsolidator_netsTPlus2AndDropsZeroedOutAndMarksShort() {
        List<ParsedHoldingDto> raw = List.of(
                ParsedHoldingDto.builder().ticker("ASELS").assetClassHint(AssetClass.EQUITY)
                        .nominalAmount(new BigDecimal("1946160.80")).totalValue(new BigDecimal("500000000"))
                        .weightRatio(new BigDecimal("0.2902")).isShort(false).build(),
                ParsedHoldingDto.builder().ticker("ASELS").assetClassHint(AssetClass.EQUITY)
                        .nominalAmount(new BigDecimal("-625000.00")).totalValue(new BigDecimal("-160580000"))
                        .weightRatio(new BigDecimal("-0.0932")).isShort(true).build(),
                ParsedHoldingDto.builder().ticker("POLHO").assetClassHint(AssetClass.EQUITY)
                        .nominalAmount(new BigDecimal("100000")).totalValue(new BigDecimal("2700000"))
                        .weightRatio(new BigDecimal("0.0324")).isShort(false).build(),
                ParsedHoldingDto.builder().ticker("POLHO").assetClassHint(AssetClass.EQUITY)
                        .nominalAmount(new BigDecimal("-100000")).totalValue(new BigDecimal("-2700000"))
                        .weightRatio(new BigDecimal("-0.0324")).isShort(true).build(),
                ParsedHoldingDto.builder().ticker("F_THYAO1026").assetClassHint(AssetClass.VIOP)
                        .nominalAmount(new BigDecimal("500")).totalValue(new BigDecimal("15000000"))
                        .weightRatio(new BigDecimal("0.1500")).isShort(true).build()
        );

        List<ParsedHoldingDto> consolidated = HoldingConsolidator.consolidate(raw);
        assertEquals(2, consolidated.size());

        ParsedHoldingDto asels = consolidated.get(0);
        assertEquals("ASELS", asels.getTicker());
        assertEquals(new BigDecimal("0.197000"), asels.getWeightRatio());
        assertFalse(asels.getIsShort());

        ParsedHoldingDto viopShort = consolidated.get(1);
        assertEquals("F_THYAO1026", viopShort.getTicker());
        assertTrue(viopShort.getIsShort());
        assertEquals(new BigDecimal("0.150000"), viopShort.getWeightRatio());
    }

    private PdfDocumentContext buildContext(List<String> rawLines, LocalDate printDate, LocalDate kapPublishDate) {
        List<String> normalized = rawLines.stream()
                .map(PdfParsingUtils::normalizeTurkishAscii)
                .toList();
        return PdfDocumentContext.builder()
                .pdfBytes(new byte[0])
                .totalPages(1)
                .extractedPages(1)
                .landscape(false)
                .rawLines(rawLines)
                .normalizedLines(normalized)
                .numberLocale(NumberLocale.TURKISH)
                .printDate(printDate)
                .kapPublishDate(kapPublishDate)
                .sniffSample(String.join("\n", normalized))
                .build();
    }
}
