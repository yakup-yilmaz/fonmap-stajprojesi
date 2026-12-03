package com.fonmap.infrastructure.parser.util;

import com.fonmap.infrastructure.parser.context.PdfDocumentContext;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fon kuruluş tarihi, SPK izin tarihi, vade ve yazdırma zaman damgalarını dışlayarak
 * portföy dağılım raporunun kesin dönem sonu tarihini çıkarır.
 */
public final class ReportDateExtractor {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");

    private static final Pattern FULL_DATE_PATTERN =
            Pattern.compile("\\b(\\d{1,2}[./-]\\d{1,2}[./-]20\\d{2}|20\\d{2}-\\d{2}-\\d{2})\\b");
    private static final Pattern PRINT_TIME_FOLLOWING_PATTERN = Pattern.compile("^\\s+\\d{1,2}:\\d{2}\\b");
    private static final Pattern NUMERIC_MONTH_YEAR_PATTERN =
            Pattern.compile("\\b(?:(0?[1-9]|1[0-2])[./-](20\\d{2})|(20\\d{2})-(0?[1-9]|1[0-2]))\\b");
    private static final Pattern SINGLE_LETTER_PERIOD_PATTERN =
            Pattern.compile("(?:^|\\s)([OSMNHTAEK])-(20\\d{2})(?:\\s|$)");
    private static final Pattern SHORT_TRADE_DATE_PATTERN =
            Pattern.compile("\\b(\\d{2})/(\\d{2})/(\\d{2})\\b");

    private static final Map<String, List<Integer>> SINGLE_LETTER_MONTHS = Map.of(
            "O", List.of(1),
            "S", List.of(2),
            "M", List.of(3, 5),
            "N", List.of(4),
            "H", List.of(6),
            "T", List.of(7),
            "A", List.of(8, 12),
            "E", List.of(9, 10),
            "K", List.of(11)
    );

    private ReportDateExtractor() {
    }

    public static LocalDate extract(PdfDocumentContext context) {
        if (context == null || context.getNormalizedLines() == null || context.getNormalizedLines().isEmpty()) {
            return null;
        }

        List<String> rawLines = context.getRawLines();
        List<String> normLines = context.getNormalizedLines();

        // Öncelik 1: Bölüm I öncesi başlık/dönem satırları
        int sectionOneLimit = findSectionOneLimit(normLines);
        for (int i = 0; i < sectionOneLimit; i++) {
            String norm = normLines.get(i);
            if (isExcludedLine(norm)) {
                continue;
            }
            String raw = rawLines.get(i);

            LocalDate monthYear = PdfParsingUtils.parseMonthYear(norm);
            if (isReasonableReportDate(monthYear)) {
                return monthYear;
            }

            LocalDate fullDate = extractLastValidDate(raw, true);
            if (isReasonableReportDate(fullDate)) {
                return fullDate;
            }

            LocalDate numericMonthYear = extractLastNumericMonthYear(norm);
            if (isReasonableReportDate(numericMonthYear)) {
                return numericMonthYear;
            }

            LocalDate singleLetter = extractSingleLetterPeriod(norm, context);
            if (isReasonableReportDate(singleLetter)) {
                return singleLetter;
            }
        }

        // Öncelik 2: İlk 60 satırdaki açıkça etiketlenmiş rapor dönemi satırları
        int labeledLimit = Math.min(normLines.size(), 60);
        for (int i = 0; i < labeledLimit; i++) {
            String norm = normLines.get(i);
            if (isExcludedLine(norm) || !isLabeledPeriodLine(norm)) {
                continue;
            }
            LocalDate fullDate = extractLastValidDate(rawLines.get(i), true);
            if (isReasonableReportDate(fullDate)) {
                return fullDate;
            }
            LocalDate monthYear = PdfParsingUtils.parseMonthYear(norm);
            if (isReasonableReportDate(monthYear)) {
                return monthYear;
            }
            LocalDate numericMonthYear = extractLastNumericMonthYear(norm);
            if (isReasonableReportDate(numericMonthYear)) {
                return numericMonthYear;
            }
        }

        // Öncelik 3: İlk 30 satırda dışlanmayan tarihler (yazdırma zaman damgaları hariç)
        int fallbackLimit = Math.min(normLines.size(), 30);
        for (int i = 0; i < fallbackLimit; i++) {
            if (isExcludedLine(normLines.get(i))) {
                continue;
            }
            LocalDate fullDate = extractLastValidDate(rawLines.get(i), true);
            if (isReasonableReportDate(fullDate)) {
                return fullDate;
            }
        }

        return null;
    }

    private static int findSectionOneLimit(List<String> normLines) {
        int max = Math.min(normLines.size(), 25);
        for (int i = 0; i < max; i++) {
            String norm = normLines.get(i);
            if (norm.contains("I-FONU TANITICI") || norm.contains("I - FONU TANITICI")
                    || norm.contains("1- FONU TANITICI") || norm.contains("1-FONU TANITICI")
                    || norm.contains("FONU TANITICI BILGILER")) {
                return i;
            }
        }
        return Math.min(normLines.size(), 20);
    }

    private static boolean isExcludedLine(String norm) {
        return norm.contains("KURULUS")
                || norm.contains("HALKA ARZ")
                || norm.contains("IZIN")
                || norm.contains("TESCIL")
                || norm.contains("IZAHNAME")
                || norm.contains("VADE")
                || norm.contains("SATIN ALIS")
                || norm.contains("IHRAC TARIH")
                || norm.contains("ODEME TARIH")
                || norm.contains("BASLANGIC");
    }

    private static boolean isLabeledPeriodLine(String norm) {
        return norm.contains("RAPOR DONEM")
                || norm.contains("DONEM SONU")
                || norm.contains("RAPOR TARIH")
                || norm.contains("TARIH:")
                || norm.contains("DONEMI")
                || norm.contains("AIT PORTFOY");
    }

    private static LocalDate extractLastValidDate(String rawLine, boolean skipPrintTimestamp) {
        Matcher matcher = FULL_DATE_PATTERN.matcher(rawLine);
        LocalDate lastDate = null;
        while (matcher.find()) {
            if (skipPrintTimestamp) {
                String tail = rawLine.substring(matcher.end());
                if (PRINT_TIME_FOLLOWING_PATTERN.matcher(tail).find()) {
                    continue;
                }
            }
            LocalDate parsed = PdfParsingUtils.parseDate(matcher.group(1));
            if (parsed != null && parsed.getYear() >= 2020) {
                lastDate = parsed;
            }
        }
        return lastDate;
    }

    private static LocalDate extractLastNumericMonthYear(String normLine) {
        Matcher matcher = NUMERIC_MONTH_YEAR_PATTERN.matcher(normLine);
        LocalDate last = null;
        while (matcher.find()) {
            int month;
            int year;
            if (matcher.group(1) != null) {
                month = Integer.parseInt(matcher.group(1));
                year = Integer.parseInt(matcher.group(2));
            } else {
                year = Integer.parseInt(matcher.group(3));
                month = Integer.parseInt(matcher.group(4));
            }
            if (year >= 2020 && month >= 1 && month <= 12) {
                last = YearMonth.of(year, month).atEndOfMonth();
            }
        }
        return last;
    }

    private static LocalDate extractSingleLetterPeriod(String normLine, PdfDocumentContext context) {
        Matcher matcher = SINGLE_LETTER_PERIOD_PATTERN.matcher(normLine);
        if (!matcher.find()) {
            return null;
        }
        String letter = matcher.group(1);
        int year = Integer.parseInt(matcher.group(2));
        if (year < 2020) {
            return null;
        }

        List<Integer> candidates = SINGLE_LETTER_MONTHS.get(letter);
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            return YearMonth.of(year, candidates.get(0)).atEndOfMonth();
        }

        // Tek harfli ay kısaltmalarında (M, A, E) yazdırma/yayın tarihi ve işlem tarihleriyle ayrım yapılır.
        LocalDate printDate = context.getPrintDate();
        if (printDate != null) {
            LocalDate resolved = disambiguateWithReferenceDate(year, candidates, printDate);
            if (resolved != null) {
                return resolved;
            }
        }

        LocalDate kapPublishDate = context.getKapPublishDate();
        if (kapPublishDate != null) {
            LocalDate resolved = disambiguateWithReferenceDate(year, candidates, kapPublishDate);
            if (resolved != null) {
                return resolved;
            }
        }

        Integer maxTradeMonth = findMaxTradeMonthForYear(context.getRawLines(), year);
        if (maxTradeMonth != null) {
            for (int i = candidates.size() - 1; i >= 0; i--) {
                int m = candidates.get(i);
                if (m <= maxTradeMonth + 1 && m >= maxTradeMonth) {
                    return YearMonth.of(year, m).atEndOfMonth();
                }
            }
            if (candidates.contains(maxTradeMonth)) {
                return YearMonth.of(year, maxTradeMonth).atEndOfMonth();
            }
        }

        LocalDate today = LocalDate.now(ISTANBUL_ZONE);
        for (int i = candidates.size() - 1; i >= 0; i--) {
            LocalDate candidateEnd = YearMonth.of(year, candidates.get(i)).atEndOfMonth();
            if (!candidateEnd.isAfter(today)) {
                return candidateEnd;
            }
        }
        return YearMonth.of(year, candidates.get(0)).atEndOfMonth();
    }

    private static LocalDate disambiguateWithReferenceDate(int targetYear, List<Integer> candidates, LocalDate refDate) {
        YearMonth inferred = refDate.getDayOfMonth() <= 20
                ? YearMonth.from(refDate).minusMonths(1)
                : YearMonth.from(refDate);
        if (inferred.getYear() == targetYear
                && candidates.contains(inferred.getMonthValue())
                && !inferred.atEndOfMonth().isAfter(refDate)) {
            return inferred.atEndOfMonth();
        }

        for (int i = candidates.size() - 1; i >= 0; i--) {
            LocalDate candidateEnd = YearMonth.of(targetYear, candidates.get(i)).atEndOfMonth();
            if (!candidateEnd.isAfter(refDate)) {
                return candidateEnd;
            }
        }
        return null;
    }

    private static Integer findMaxTradeMonthForYear(List<String> rawLines, int targetYear) {
        Integer maxMonth = null;
        for (String line : rawLines) {
            Matcher m = SHORT_TRADE_DATE_PATTERN.matcher(line);
            while (m.find()) {
                int day = Integer.parseInt(m.group(1));
                int month = Integer.parseInt(m.group(2));
                int year = 2000 + Integer.parseInt(m.group(3));
                if (year == targetYear && day >= 1 && day <= 31 && month >= 1 && month <= 12) {
                    if (maxMonth == null || month > maxMonth) {
                        maxMonth = month;
                    }
                }
            }
        }
        return maxMonth;
    }

    private static boolean isReasonableReportDate(LocalDate date) {
        return date != null
                && date.getYear() >= 2020
                && date.getYear() <= java.time.Year.now(ISTANBUL_ZONE).getValue() + 1;
    }
}
