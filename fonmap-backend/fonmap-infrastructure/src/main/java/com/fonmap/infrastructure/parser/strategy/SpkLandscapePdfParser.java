package com.fonmap.infrastructure.parser.strategy;

import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.parser.context.NumberLocale;
import com.fonmap.infrastructure.parser.context.PdfDocumentContext;
import com.fonmap.infrastructure.parser.context.PdfDocumentExtractor;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;
import com.fonmap.infrastructure.parser.util.HoldingConsolidator;
import com.fonmap.infrastructure.parser.util.PdfParsingUtils;
import com.fonmap.infrastructure.parser.util.ReportDateExtractor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standart SPK Tablo III yatay formatındaki KAP portföy dağılım PDF'leri için ayrıştırıcı strateji.
 */
@Component
@Order(2)
@Slf4j
public class SpkLandscapePdfParser implements PdfParserStrategy {

    public static final String STRATEGY_NAME = "SPK_LANDSCAPE_STRATEGY";

    private static final Pattern TAKASBANK_ID_PATTERN = Pattern.compile("\\b\\d{16,30}\\b");
    private static final Pattern TURKISH_THOUSANDS_PATTERN = Pattern.compile("\\d{1,3}\\.\\d{3},\\d{2}");
    private static final Pattern ENGLISH_THOUSANDS_PATTERN = Pattern.compile("\\d{1,3},\\d{3}\\.\\d{2}");
    private static final Pattern TNV_PATTERN = Pattern.compile(
            "(?:FON\\s+(?:TOPLAM|PORTF[OÖ]Y)\\s+DE[GĞ]ER[Iİ]|PORTF[OÖ]Y\\s+DE[GĞ]ER[Iİ]|NET\\s+VARLIK\\s+DE[GĞ]ER[Iİ]|(?:D\\.\\s*)?TOPLAM\\s+DE[GĞ]ER)\\s*(?:\\(TL\\))?\\s*[:=-]?\\s*([0-9.,]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DATE_TOKEN_PATTERN = Pattern.compile("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$");
    private static final Pattern LONG_INT_PATTERN = Pattern.compile("^\\d{7,}$");
    private static final Pattern NUMBER_TOKEN_PATTERN = Pattern.compile(
            "^\\(?-?(?:[0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]+)?|[0-9]+(?:[.,][0-9]+)?)\\)?%?$");

    @Override
    public boolean supports(String fundCode, String managerName) {
        return false;
    }

    @Override
    public int sniffScore(byte[] pdfContent, String textSample, boolean isLandscape) {
        if (textSample == null || textSample.isBlank()) {
            return 0;
        }
        String norm = PdfParsingUtils.normalizeTurkishAscii(textSample);
        boolean hasTakasbank = TAKASBANK_ID_PATTERN.matcher(norm).find();
        boolean looksEnglish = ENGLISH_THOUSANDS_PATTERN.matcher(norm).find()
                && !TURKISH_THOUSANDS_PATTERN.matcher(norm).find();
        if (hasTakasbank && looksEnglish) {
            return 10;
        }
        return computeSpkScore(norm, isLandscape, !looksEnglish);
    }

    @Override
    public int sniffDocumentScore(PdfDocumentContext context) {
        if (context == null || context.getSniffSample() == null) {
            return 0;
        }
        String norm = context.getSniffSample();
        boolean hasTakasbank = TAKASBANK_ID_PATTERN.matcher(norm).find();
        if (hasTakasbank && context.getNumberLocale() == NumberLocale.ENGLISH) {
            return 10;
        }
        return computeSpkScore(norm, context.isLandscape(), context.getNumberLocale() != NumberLocale.ENGLISH);
    }

    private int computeSpkScore(String norm, boolean isLandscape, boolean isTurkishLocale) {
        boolean hasSpkHeader = norm.contains("III-FON PORTFOY DEGERI TABLOSU")
                || norm.contains("III - FON PORTFOY DEGERI TABLOSU")
                || (norm.contains("MENKUL KIYMET") && norm.contains("RAYIC DEGER") && norm.contains("GRUP TOPLAM"));

        if (!isLandscape && !hasSpkHeader) {
            return 0;
        }

        int score = hasSpkHeader ? 150 : 50;
        if (norm.contains("PORTFOY DAGILIM") || norm.contains("FON PORTFOY DEGERI")) {
            score += 20;
        }
        if (isTurkishLocale || TURKISH_THOUSANDS_PATTERN.matcher(norm).find()) {
            score += 30;
        }
        return score;
    }

    @Override
    public String getStrategyName() {
        return STRATEGY_NAME;
    }

    @Override
    public ParsedPortfolioReportDto parse(byte[] pdfContent, String fundCode) throws Exception {
        PdfDocumentContext context = PdfDocumentExtractor.extract(pdfContent, null);
        return parseDocument(context, fundCode);
    }

    @Override
    public ParsedPortfolioReportDto parseDocument(PdfDocumentContext context, String fundCode) {
        if (context == null) {
            throw new IllegalArgumentException("PDF icerigi bos olamaz: " + fundCode);
        }

        List<String> rawLines = context.getRawLines();
        List<String> normLines = context.getNormalizedLines();
        NumberLocale locale = context.getNumberLocale();
        boolean isTurkish = locale != NumberLocale.ENGLISH;

        LocalDate reportDate = ReportDateExtractor.extract(context);
        BigDecimal totalNetAssetValue = extractTnv(rawLines, locale);
        List<ParsedHoldingDto> rawHoldings = extractHoldings(rawLines, normLines, totalNetAssetValue, isTurkish);
        List<ParsedHoldingDto> holdings = HoldingConsolidator.consolidate(rawHoldings);

        log.debug("[SpkLandscapePdfParser] Fon='{}', Tarih={}, TNV={}, Holding={}",
                fundCode, reportDate, totalNetAssetValue, holdings.size());

        return ParsedPortfolioReportDto.builder()
                .fundCode(fundCode != null ? fundCode.toUpperCase(Locale.ROOT) : "UNKNOWN")
                .reportDate(reportDate)
                .totalNetAssetValue(totalNetAssetValue)
                .holdings(holdings)
                .build();
    }

    private BigDecimal extractTnv(List<String> rawLines, NumberLocale locale) {
        for (String line : rawLines) {
            Matcher matcher = TNV_PATTERN.matcher(line);
            if (matcher.find()) {
                BigDecimal tnv = PdfParsingUtils.parseDecimal(matcher.group(1), locale);
                if (tnv.compareTo(BigDecimal.ZERO) > 0) {
                    return tnv;
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private List<ParsedHoldingDto> extractHoldings(List<String> rawLines, List<String> normLines,
                                                   BigDecimal tnv, boolean isTurkish) {
        List<ParsedHoldingDto> results = new ArrayList<>();
        AssetClass currentSection = AssetClass.EQUITY;
        boolean inShortSubsection = false;
        boolean inHoldingsTable = false;

        for (int i = 0; i < rawLines.size(); i++) {
            String trimmed = rawLines.get(i).trim();
            if (trimmed.isBlank()) {
                continue;
            }
            String norm = normLines.get(i);

            if (norm.contains("PORTFOY DEGERI TABLOSU")
                    || norm.contains("PORTFOY DAGILIMI")
                    || norm.contains("III-FON")
                    || norm.contains("III - FON")) {
                inHoldingsTable = true;
                continue;
            }
            if (!inHoldingsTable) {
                continue;
            }

            if (norm.contains("IV-FON") || norm.contains("IV - FON") || norm.contains("IV- FON")
                    || norm.contains("IV. FON")
                    || norm.contains("FON TOPLAM DEGERI TABLOSU")
                    || norm.contains("VII-PORTFOY") || norm.contains("VII - PORTFOY")
                    || norm.contains("PORTFOYDEN SATIS") || norm.contains("PORTFOYE ALIS")) {
                break;
            }

            if (isHeaderOrSummaryLine(norm)) {
                continue;
            }

            // Parasal değer sütunu içermeyen satırlar bölüm başlığı olarak değerlendirilir.
            boolean hasMonetaryData = countNumericTokens(trimmed) >= 2;
            if (!hasMonetaryData) {
                if (norm.contains("PAYLAR") || norm.contains("HISSE SENET")
                        || norm.equals("A.PAY") || norm.startsWith("A.PAY ")) {
                    currentSection = AssetClass.EQUITY;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("TUREV") || norm.contains("VIOP")) {
                    currentSection = AssetClass.VIOP;
                    inShortSubsection = norm.contains("KISA") || norm.contains("SHORT");
                    continue;
                } else if (norm.contains("T.REPO") || norm.contains("T. REPO")
                        || norm.contains("TERS REPO") || norm.contains("PARA PIYASASI") || norm.contains("BPP")) {
                    currentSection = AssetClass.DEPOSIT;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("TAHVIL") || norm.contains("BONO") || norm.contains("KIRA SERTIFIKA")
                        || norm.contains("SUKUK") || norm.contains("BORCLANMA ARACLARI")) {
                    currentSection = AssetClass.BOND;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("Y.FONU") || norm.contains("YATIRIM FONU") || norm.contains("FON KATILMA PAY")) {
                    currentSection = AssetClass.FUND;
                    inShortSubsection = false;
                    continue;
                } else if (currentSection == AssetClass.VIOP && (norm.equals("KISA") || norm.startsWith("KISA ") || norm.contains("SHORT"))) {
                    inShortSubsection = true;
                    continue;
                } else if (currentSection == AssetClass.VIOP && (norm.equals("UZUN") || norm.startsWith("UZUN ") || norm.contains("LONG"))) {
                    inShortSubsection = false;
                    continue;
                }
            }

            ParsedHoldingDto holding = parseLine(rawLines, normLines, i, currentSection, inShortSubsection, tnv, isTurkish);
            if (holding != null) {
                results.add(holding);
            }
        }
        return results;
    }

    private ParsedHoldingDto parseLine(List<String> rawLines, List<String> normLines, int currentIndex,
                                       AssetClass sectionHint, boolean inShortSubsection,
                                       BigDecimal tnv, boolean isTurkish) {
        String line = rawLines.get(currentIndex).trim();
        String normLine = normLines.get(currentIndex);
        String[] tokens = line.split("\\s+");
        if (tokens.length < 4) {
            return null;
        }

        if (normLine.contains("FON PORTFOY") || normLine.contains("FON TOPLAM")) {
            return null;
        }

        String tickerCandidate = resolveTicker(tokens[0], normLine);
        if (tickerCandidate == null) {
            return null;
        }

        Optional<String> isinOpt = PdfParsingUtils.extractIsin(line);
        if (isinOpt.isEmpty()) {
            for (int k = 1; k <= 12 && currentIndex + k < rawLines.size(); k++) {
                String nextNorm = normLines.get(currentIndex + k);
                if (nextNorm.contains("TOPLAM") || nextNorm.contains("PORTFOY DEGERI") || nextNorm.contains("IV-FON")) {
                    break;
                }
                if (k > 1 && looksLikeNewHoldingRow(rawLines.get(currentIndex + k))) {
                    break;
                }
                Optional<String> lookaheadIsin = PdfParsingUtils.extractIsin(rawLines.get(currentIndex + k));
                if (lookaheadIsin.isPresent()) {
                    isinOpt = lookaheadIsin;
                    break;
                }
            }
        }
        String isinCode = isinOpt.orElse(null);

        List<NumberToken> numTokens = extractNumberTokens(tokens, isTurkish);
        if (numTokens.isEmpty()) {
            return null;
        }

        // Sağdan sola: FTD% en sağdaki <=100 yüzde token'ıdır; öncesinde en fazla 2 grup/FPD% sütunu bulunur.
        int weightTokenPos = -1;
        BigDecimal parsedWeight = null;
        for (int idx = numTokens.size() - 1; idx >= Math.max(0, numTokens.size() - 3); idx--) {
            NumberToken nt = numTokens.get(idx);
            if (nt.value.abs().compareTo(BigDecimal.valueOf(100)) <= 0) {
                weightTokenPos = idx;
                parsedWeight = nt.value.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
                break;
            }
        }

        int firstTrailingPctPos = weightTokenPos;
        if (weightTokenPos >= 0) {
            int skipped = 0;
            for (int idx = weightTokenPos - 1; idx >= 0 && skipped < 2; idx--) {
                NumberToken prev = numTokens.get(idx);
                if (prev.value.abs().compareTo(BigDecimal.valueOf(100)) <= 0 && prev.decimalPlaces <= 2) {
                    firstTrailingPctPos = idx;
                    skipped++;
                } else {
                    break;
                }
            }
        }

        int valueEndExclusive = firstTrailingPctPos > 0 ? firstTrailingPctPos : numTokens.size();
        BigDecimal totalValue = valueEndExclusive > 0 ? numTokens.get(valueEndExclusive - 1).value : BigDecimal.ZERO;

        BigDecimal nominalAmount = BigDecimal.ZERO;
        BigDecimal unitCost = BigDecimal.ZERO;
        BigDecimal reportPrice = BigDecimal.ZERO;

        if (valueEndExclusive >= 4) {
            nominalAmount = numTokens.get(0).value;
            unitCost = numTokens.get(1).value;
            reportPrice = numTokens.get(valueEndExclusive - 2).value;
        } else if (valueEndExclusive >= 2) {
            nominalAmount = numTokens.get(0).value;
            if (nominalAmount.compareTo(BigDecimal.ZERO) != 0 && totalValue.compareTo(BigDecimal.ZERO) != 0) {
                reportPrice = totalValue.abs().divide(nominalAmount.abs(), 6, RoundingMode.HALF_UP);
            }
        }

        // TNV üzerinden işaret korunarak çapraz ağırlık doğrulaması yapılır.
        if (tnv != null && tnv.compareTo(BigDecimal.ZERO) > 0 && totalValue.compareTo(BigDecimal.ZERO) != 0) {
            BigDecimal theoretical = totalValue.divide(tnv, 6, RoundingMode.HALF_UP);
            if (parsedWeight == null || parsedWeight.compareTo(BigDecimal.ZERO) == 0
                    || parsedWeight.subtract(theoretical).abs().compareTo(new BigDecimal("0.05")) > 0) {
                parsedWeight = theoretical;
            }
        }

        if (parsedWeight == null || (parsedWeight.compareTo(BigDecimal.ZERO) == 0 && totalValue.compareTo(BigDecimal.ZERO) == 0)) {
            return null;
        }

        boolean isShort = inShortSubsection
                || nominalAmount.compareTo(BigDecimal.ZERO) < 0
                || totalValue.compareTo(BigDecimal.ZERO) < 0
                || parsedWeight.compareTo(BigDecimal.ZERO) < 0;

        AssetClass effectiveClass = classifyAsset(sectionHint, tickerCandidate, isinCode, normLine);
        String securityName = HoldingConsolidator.cleanExtractedSecurityName(line, tickerCandidate, isinCode);

        return ParsedHoldingDto.builder()
                .ticker(tickerCandidate)
                .securityName(securityName)
                .isinCode(isinCode)
                .nominalAmount(nominalAmount)
                .unitCost(unitCost)
                .reportPrice(reportPrice.abs())
                .totalValue(totalValue)
                .weightRatio(parsedWeight)
                .isShort(isShort)
                .assetClassHint(effectiveClass)
                .build();
    }

    private String resolveTicker(String firstToken, String normLine) {
        if (normLine.contains("VIOP") && (normLine.contains("TEMINAT") || normLine.contains("NAKIT"))) {
            return "VIOP_TEMINAT";
        }
        String raw = firstToken.trim().toUpperCase(Locale.ROOT).replaceAll("\\.E$", "");
        String candidate = raw.replaceAll("[^A-Z0-9_]", "");
        if (candidate.length() < 2 || candidate.matches("^\\d+$") || HoldingConsolidator.INVALID_TICKERS.contains(candidate)) {
            return null;
        }
        return candidate;
    }

    private AssetClass classifyAsset(AssetClass sectionHint, String ticker, String isinCode, String normLine) {
        if (normLine.contains("TEMINAT") || normLine.contains("TAKASBANK")
                || normLine.contains("TERS REPO") || normLine.contains("T.REPO") || "VIOP_TEMINAT".equals(ticker)) {
            return AssetClass.DEPOSIT;
        }
        if (ticker.startsWith("F_") || normLine.contains("VIOP")) {
            return AssetClass.VIOP;
        }
        if (ticker.startsWith("TRT") || (isinCode != null && isinCode.startsWith("TRT"))) {
            return sectionHint == AssetClass.DEPOSIT ? AssetClass.DEPOSIT : AssetClass.BOND;
        }
        return sectionHint;
    }

    private List<NumberToken> extractNumberTokens(String[] tokens, boolean isTurkish) {
        List<NumberToken> result = new ArrayList<>();
        for (String token : tokens) {
            if (LONG_INT_PATTERN.matcher(token).matches() || DATE_TOKEN_PATTERN.matcher(token).matches()) {
                continue;
            }
            if (NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                BigDecimal val = isTurkish
                        ? PdfParsingUtils.parseTurkishDecimal(token)
                        : PdfParsingUtils.parseEnglishDecimal(token);
                int decimals = countDecimalPlaces(token, isTurkish);
                result.add(new NumberToken(val, decimals));
            }
        }
        return result;
    }

    private int countDecimalPlaces(String token, boolean isTurkish) {
        char sep = isTurkish ? ',' : '.';
        int idx = token.lastIndexOf(sep);
        if (idx < 0) {
            return 0;
        }
        String tail = token.substring(idx + 1).replaceAll("[^0-9]", "");
        return tail.length();
    }

    private int countNumericTokens(String line) {
        int count = 0;
        for (String token : line.split("\\s+")) {
            if (!LONG_INT_PATTERN.matcher(token).matches()
                    && !DATE_TOKEN_PATTERN.matcher(token).matches()
                    && NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                count++;
            }
        }
        return count;
    }

    private boolean looksLikeNewHoldingRow(String line) {
        String[] tokens = line.trim().split("\\s+");
        return tokens.length >= 4 && countNumericTokens(line) >= 3;
    }

    private boolean isHeaderOrSummaryLine(String norm) {
        return norm.startsWith("MENKUL KIYMET")
                || norm.contains("GRUP TOPLAM")
                || norm.contains("GENEL TOPLAM")
                || norm.contains("FON PORTFOY")
                || norm.contains("FON TOPLAM")
                || norm.contains("HAZIR DEGER")
                || norm.contains("ALACAKLAR")
                || norm.contains("BORCLAR")
                || norm.contains("BIRIM ALIS")
                || norm.contains("RAYIC DEGER")
                || norm.contains("NOMINAL DEGER")
                || norm.contains("IHRACCI KURUM")
                || norm.contains("VADEYE KALAN")
                || norm.contains("PORTFOY DEGERI TABLOSU")
                || norm.contains("ISIN KODU")
                || norm.contains("SOZLESM")
                || norm.contains("ISKONTO");
    }

    private record NumberToken(BigDecimal value, int decimalPlaces) {
    }
}
