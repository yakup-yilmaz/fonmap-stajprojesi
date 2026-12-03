package com.fonmap.infrastructure.parser.context;

import com.fonmap.infrastructure.parser.util.PdfParsingUtils;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF metnini sayfa sayfa tembel olarak çıkarır; Bölüm IV/VII (işlem defteri) başladığında
 * durarak yüzlerce sayfalık hareket kayıtlarının belleğe yüklenmesini engeller.
 */
public final class PdfDocumentExtractor {

    private static final Pattern TURKISH_THOUSANDS_PATTERN = Pattern.compile("\\b\\d{1,3}\\.\\d{3},\\d{2}\\b");
    private static final Pattern TURKISH_DECIMALS_PATTERN = Pattern.compile("\\b\\d+,\\d{2,6}\\b");
    private static final Pattern ENGLISH_THOUSANDS_PATTERN = Pattern.compile("\\b\\d{1,3},\\d{3}\\.\\d{2}\\b");
    private static final Pattern ENGLISH_DECIMALS_PATTERN = Pattern.compile("\\b\\d+\\.\\d{6}\\b");
    private static final Pattern PRINT_TIMESTAMP_PATTERN = Pattern.compile("\\b(\\d{1,2}[./]\\d{1,2}[./]20\\d{2})\\s+\\d{1,2}:\\d{2}\\b");

    private PdfDocumentExtractor() {
    }

    public static PdfDocumentContext extract(byte[] pdfBytes, LocalDate kapPublishDate) throws IOException {
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("PDF icerigi bos olamaz.");
        }

        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            int totalPages = document.getNumberOfPages();
            if (totalPages == 0) {
                throw new IllegalArgumentException("PDF belgesinde hic sayfa bulunamadi.");
            }

            boolean isLandscape = detectLandscape(document.getPage(0));
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);

            List<String> rawLines = new ArrayList<>();
            List<String> normalizedLines = new ArrayList<>();
            StringBuilder sniffBuilder = new StringBuilder();

            boolean seenHoldingsSection = false;
            boolean inSectionFour = false;
            int sectionFourLinesRemaining = 0;
            int extractedPages = 0;

            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document);
                extractedPages = page;

                String[] pageLines = pageText.split("\\r?\\n");
                boolean reachedEndSection = false;

                for (String rawLine : pageLines) {
                    String norm = PdfParsingUtils.normalizeTurkishAscii(rawLine);
                    rawLines.add(rawLine);
                    normalizedLines.add(norm);

                    if (page <= 3) {
                        sniffBuilder.append(norm).append('\n');
                    }

                    if (!seenHoldingsSection && isHoldingsStartMarker(norm)) {
                        seenHoldingsSection = true;
                    } else if (seenHoldingsSection) {
                        if (isTransactionLedgerStopMarker(norm)) {
                            reachedEndSection = true;
                            break;
                        }
                        if (!inSectionFour && isSectionFourSummaryMarker(norm)) {
                            inSectionFour = true;
                            sectionFourLinesRemaining = 35;
                        } else if (inSectionFour && --sectionFourLinesRemaining <= 0) {
                            reachedEndSection = true;
                            break;
                        }
                    }
                }

                if (reachedEndSection) {
                    break;
                }
            }

            NumberLocale locale = detectNumberLocale(rawLines);
            LocalDate printDate = extractPrintDate(rawLines);

            return PdfDocumentContext.builder()
                    .pdfBytes(pdfBytes)
                    .totalPages(totalPages)
                    .extractedPages(extractedPages)
                    .landscape(isLandscape)
                    .rawLines(rawLines)
                    .normalizedLines(normalizedLines)
                    .numberLocale(locale)
                    .kapPublishDate(kapPublishDate)
                    .printDate(printDate)
                    .sniffSample(sniffBuilder.toString())
                    .build();
        }
    }

    private static boolean detectLandscape(PDPage firstPage) {
        PDRectangle mediaBox = firstPage.getMediaBox();
        int rotation = Math.floorMod(firstPage.getRotation(), 360);
        return (rotation == 90 || rotation == 270)
                ? mediaBox.getHeight() > mediaBox.getWidth()
                : mediaBox.getWidth() > mediaBox.getHeight();
    }

    private static boolean isHoldingsStartMarker(String norm) {
        return norm.contains("III-FON")
                || norm.contains("III - FON")
                || norm.contains("III. FON")
                || norm.contains("PORTFOY DEGERI TABLOSU")
                || norm.contains("HISSE SENETLERI")
                || norm.contains("PAY SENETLERI");
    }

    private static boolean isSectionFourSummaryMarker(String norm) {
        return norm.contains("IV-FON")
                || norm.contains("IV - FON")
                || norm.contains("IV- FON")
                || norm.contains("IV. FON")
                || norm.contains("FON TOPLAM DEGERI TABLOSU");
    }

    private static boolean isTransactionLedgerStopMarker(String norm) {
        return norm.contains("VII-PORTFOY")
                || norm.contains("VII - PORTFOY")
                || norm.contains("VII. PORTFOY")
                || norm.contains("PORTFOYDEN SATIS")
                || norm.contains("PORTFOYE ALIS");
    }

    private static NumberLocale detectNumberLocale(List<String> lines) {
        int trScore = 0;
        int enScore = 0;
        for (String line : lines) {
            if (TURKISH_THOUSANDS_PATTERN.matcher(line).find()) trScore += 3;
            if (TURKISH_DECIMALS_PATTERN.matcher(line).find()) trScore += 1;
            if (ENGLISH_THOUSANDS_PATTERN.matcher(line).find()) enScore += 3;
            if (ENGLISH_DECIMALS_PATTERN.matcher(line).find()) enScore += 2;
        }
        if (trScore > enScore) return NumberLocale.TURKISH;
        if (enScore > trScore) return NumberLocale.ENGLISH;
        return NumberLocale.UNKNOWN;
    }

    private static LocalDate extractPrintDate(List<String> rawLines) {
        for (String line : rawLines) {
            Matcher m = PRINT_TIMESTAMP_PATTERN.matcher(line);
            if (m.find()) {
                LocalDate parsed = PdfParsingUtils.parseDate(m.group(1));
                if (parsed != null && parsed.getYear() >= 2020) {
                    return parsed;
                }
            }
        }
        return null;
    }
}
