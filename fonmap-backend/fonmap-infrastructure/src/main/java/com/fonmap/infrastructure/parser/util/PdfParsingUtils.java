package com.fonmap.infrastructure.parser.util;

import com.fonmap.infrastructure.parser.context.NumberLocale;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * KAP portföy PDF'lerinden okunan Türkçe/İngilizce sayı, yüzde, parantezli negatif tutar,
 * ISIN kodu ve tarih metinlerini standartlaştıran ayrıştırma yardımcı sınıfı.
 */
public final class PdfParsingUtils {

    private static final Pattern ISIN_PATTERN = Pattern.compile("\\b([A-Z]{2}[A-Z0-9]{9}[0-9])\\b");

    private static final Pattern PARENTHESES_NEGATIVE_PATTERN =
            Pattern.compile("^\\s*\\((.*)\\)\\s*(?:%|TL|TRY|USD|EUR)?\\s*$", Pattern.CASE_INSENSITIVE);

    private static final DateTimeFormatter[] DATE_FORMATTERS = new DateTimeFormatter[] {
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd.MM.yyyy"),
            DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd"),
            DateTimeFormatter.ofPattern("d/M/yyyy"),
            DateTimeFormatter.ofPattern("d.M.yyyy"),
            DateTimeFormatter.ofPattern("d-M-yyyy")
    };

    private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(20\\d{2})\\b");
    private static final Pattern TURKISH_MONTH_PATTERN = Pattern.compile(
            "\\b(OCAK|SUBAT|MART|NISAN|MAYIS|HAZIRAN|TEMMUZ|AGUSTOS|EYLUL|EKIM|KASIM|ARALIK)\\b");
    private static final Map<String, Integer> TURKISH_MONTHS = Map.ofEntries(
            Map.entry("OCAK", 1),
            Map.entry("SUBAT", 2),
            Map.entry("MART", 3),
            Map.entry("NISAN", 4),
            Map.entry("MAYIS", 5),
            Map.entry("HAZIRAN", 6),
            Map.entry("TEMMUZ", 7),
            Map.entry("AGUSTOS", 8),
            Map.entry("EYLUL", 9),
            Map.entry("EKIM", 10),
            Map.entry("KASIM", 11),
            Map.entry("ARALIK", 12)
    );

    private PdfParsingUtils() {
        throw new UnsupportedOperationException("Utility sinifi orneklenemez.");
    }

    public static BigDecimal parseTurkishDecimal(String text) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }

        String cleaned = text.trim();
        boolean isNegative = isNegativeOrParenthesized(cleaned);

        cleaned = cleanNumberCharacters(cleaned);
        cleaned = cleaned.replace(".", "").replace(",", ".");

        if (cleaned.isBlank() || "-".equals(cleaned)) {
            return BigDecimal.ZERO;
        }

        try {
            BigDecimal result = new BigDecimal(cleaned);
            return isNegative ? result.abs().negate() : result;
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    public static BigDecimal parseEnglishDecimal(String text) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }

        String cleaned = text.trim();
        boolean isNegative = isNegativeOrParenthesized(cleaned);

        cleaned = cleanNumberCharacters(cleaned);
        cleaned = cleaned.replace(",", "");

        if (cleaned.isBlank() || "-".equals(cleaned)) {
            return BigDecimal.ZERO;
        }

        try {
            BigDecimal result = new BigDecimal(cleaned);
            return isNegative ? result.abs().negate() : result;
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    /**
     * Nokta ve virgül konum/sayısına göre Türkçe veya İngilizce sayı formatını otomatik algılayarak ayrıştırır.
     */
    public static BigDecimal parseAutoDecimal(String text) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }

        String trimmed = text.trim();
        boolean hasComma = trimmed.contains(",");
        boolean hasDot = trimmed.contains(".");

        if (hasComma && hasDot) {
            int lastCommaIndex = trimmed.lastIndexOf(',');
            int lastDotIndex = trimmed.lastIndexOf('.');
            if (lastCommaIndex > lastDotIndex) {
                return parseTurkishDecimal(trimmed);
            } else {
                return parseEnglishDecimal(trimmed);
            }
        } else if (hasComma) {
            long commaCount = trimmed.chars().filter(ch -> ch == ',').count();
            if (commaCount > 1) {
                return parseEnglishDecimal(trimmed);
            }
            return parseTurkishDecimal(trimmed);
        } else if (hasDot) {
            long dotCount = trimmed.chars().filter(ch -> ch == '.').count();
            if (dotCount > 1) {
                return parseTurkishDecimal(trimmed);
            }
            return parseEnglishDecimal(trimmed);
        }

        return parseEnglishDecimal(trimmed);
    }

    public static BigDecimal parseDecimal(String text, NumberLocale locale) {
        if (locale == NumberLocale.TURKISH) {
            return parseTurkishDecimal(text);
        }
        if (locale == NumberLocale.ENGLISH) {
            return parseEnglishDecimal(text);
        }
        return parseAutoDecimal(text);
    }

    /**
     * PDF tablosundaki yüzde değerini (ör. "%8,20" veya "8,20") 100'e bölerek 6 basamaklı orana (0.082000) çevirir.
     */
    public static BigDecimal parsePercentage(String text, boolean isTurkish) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }

        BigDecimal rawValue = isTurkish ? parseTurkishDecimal(text) : parseEnglishDecimal(text);
        if (rawValue.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }

        return rawValue.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
    }

    public static Optional<String> extractIsin(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }

        Matcher matcher = ISIN_PATTERN.matcher(text.toUpperCase(Locale.ROOT));
        if (matcher.find()) {
            return Optional.of(matcher.group(1));
        }

        return Optional.empty();
    }

    public static String normalizeTurkishAscii(String text) {
        if (text == null) {
            return "";
        }
        return text.toUpperCase(Locale.forLanguageTag("tr-TR"))
                .replace("İ", "I")
                .replace("I", "I")
                .replace("Ş", "S")
                .replace("Ğ", "G")
                .replace("Ü", "U")
                .replace("Ö", "O")
                .replace("Ç", "C")
                .replace("Â", "A")
                .replace("Î", "I")
                .replace("Û", "U");
    }

    public static String cleanSecurityName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }

        return rawName.replaceAll("[\\r\\n\\t]+", " ")
                .replaceAll("[\"\'`]", "")
                .replaceAll("\\s{2,}", " ")
                .trim();
    }

    public static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }

        String cleaned = text.trim();
        for (DateTimeFormatter formatter : DATE_FORMATTERS) {
            try {
                return LocalDate.parse(cleaned, formatter);
            } catch (DateTimeParseException ignored) {
            }
        }

        return parseMonthYear(cleaned);
    }

    /**
     * Türkçe ay-yıl başlıklarını (ör. "EYLUL 2026", "OCAK - EKIM 2026") ayrıştırır;
     * aralık satırlarında son ay-yıl çiftinin ay sonu tarihini döner.
     */
    public static LocalDate parseMonthYear(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }

        String upper = normalizeTurkishAscii(text);

        Matcher yearMatcher = YEAR_PATTERN.matcher(upper);
        Integer lastYear = null;
        while (yearMatcher.find()) {
            int candidate = Integer.parseInt(yearMatcher.group(1));
            if (candidate >= 2020) {
                lastYear = candidate;
            }
        }
        if (lastYear == null) {
            return null;
        }

        Matcher monthMatcher = TURKISH_MONTH_PATTERN.matcher(upper);
        Integer lastMonth = null;
        while (monthMatcher.find()) {
            lastMonth = TURKISH_MONTHS.get(monthMatcher.group(1));
        }

        if (lastMonth != null) {
            return YearMonth.of(lastYear, lastMonth).atEndOfMonth();
        }

        return null;
    }

    public static boolean isNegativeOrParenthesized(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("-")) {
            return true;
        }
        Matcher matcher = PARENTHESES_NEGATIVE_PATTERN.matcher(trimmed);
        return matcher.matches();
    }

    private static String cleanNumberCharacters(String text) {
        Matcher parenMatcher = PARENTHESES_NEGATIVE_PATTERN.matcher(text.trim());
        String inner = parenMatcher.matches() ? parenMatcher.group(1) : text;

        return inner.replaceAll("[^0-9.,\\-]", "").trim();
    }
}
