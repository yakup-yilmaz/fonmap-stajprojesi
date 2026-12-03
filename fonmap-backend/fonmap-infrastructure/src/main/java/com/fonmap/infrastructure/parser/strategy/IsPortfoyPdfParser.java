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
 * Uzun Takasbank saklama numaraları ve İngilizce sayı formatı içeren İş Portföy KAP PDF'leri için ayrıştırıcı strateji.
 */
@Component
@Order(1)
@Slf4j
public class IsPortfoyPdfParser implements PdfParserStrategy {

    public static final String STRATEGY_NAME = "IS_PORTFOY_STRATEGY";

    private static final Pattern TAKASBANK_ID_PATTERN = Pattern.compile("\\b\\d{16,30}\\b");
    private static final Pattern ENGLISH_THOUSANDS_PATTERN = Pattern.compile("\\d{1,3},\\d{3}\\.\\d{2}");
    private static final Pattern ENGLISH_SIX_DECIMALS_PATTERN = Pattern.compile("\\b\\d+\\.\\d{6}\\b");
    private static final Pattern TNV_PATTERN = Pattern.compile(
            "(?:FON\\s+(?:TOPLAM|PORTF[OÖ]Y)\\s+DE[GĞ]ER[Iİ]|PORTF[OÖ]Y\\s+DE[GĞ]ER[Iİ]|NET\\s+VARLIK\\s+DE[GĞ]ER[Iİ])\\s*[:=-]?\\s*([0-9.,]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern UNIT_PRICE_PATTERN = Pattern.compile(
            "(?:AY\\s+SONU\\s+PAY\\s+F[İIıi]YAT[Iİıi]|PAY\\s+F[İIıi]YAT[Iİıi])\\s*(?:\\(TL\\))?\\s*[:=-]?\\s*([0-9.,]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SHARE_COUNT_PATTERN = Pattern.compile(
            "(?:KAT[İIıi]LMA\\s+PAY[İIıi]\\s+SAY[İIıi]S[İIıi]|PAY\\s+SAY[İIıi]S[İIıi])\\s*[:=-]?\\s*([0-9.,]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DATE_TOKEN_PATTERN = Pattern.compile("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$");
    private static final Pattern LONG_INT_PATTERN = Pattern.compile("^\\d{7,}$");
    private static final Pattern ENGLISH_NUMBER_TOKEN = Pattern.compile(
            "^\\(?-?(?:[0-9]{1,3}(?:,[0-9]{3})*(?:\\.[0-9]+)?|[0-9]+(?:\\.[0-9]+)?)\\)?%?$");

    @Override
    public boolean supports(String fundCode, String managerName) {
        return fundCode != null && "TTE".equalsIgnoreCase(fundCode.trim());
    }

    @Override
    public int sniffScore(byte[] pdfContent, String textSample, boolean isLandscape) {
        if (textSample == null || textSample.isBlank()) {
            return 0;
        }
        String norm = PdfParsingUtils.normalizeTurkishAscii(textSample);
        if (!TAKASBANK_ID_PATTERN.matcher(norm).find()) {
            return 0;
        }
        int score = 90;
        if (norm.contains("IS PORTFOY")) {
            score += 80;
        }
        if (ENGLISH_THOUSANDS_PATTERN.matcher(norm).find() || ENGLISH_SIX_DECIMALS_PATTERN.matcher(norm).find()) {
            score += 50;
        }
        return score;
    }

    @Override
    public int sniffDocumentScore(PdfDocumentContext context) {
        if (context == null || context.getSniffSample() == null) {
            return 0;
        }
        String norm = context.getSniffSample();
        if (!TAKASBANK_ID_PATTERN.matcher(norm).find()) {
            return 0;
        }
        int score = 90;
        if (norm.contains("IS PORTFOY")) {
            score += 80;
        }
        if (context.getNumberLocale() == NumberLocale.ENGLISH
                || ENGLISH_THOUSANDS_PATTERN.matcher(norm).find()
                || ENGLISH_SIX_DECIMALS_PATTERN.matcher(norm).find()) {
            score += 50;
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

        LocalDate reportDate = ReportDateExtractor.extract(context);
        BigDecimal totalNetAssetValue = extractTnv(rawLines);
        BigDecimal stockRatio = extractRatio(rawLines, normLines, "HISSE");
        BigDecimal viopCashRatio = extractRatio(rawLines, normLines, "VIOP");
        BigDecimal unitSharePrice = extractPatternValue(rawLines, UNIT_PRICE_PATTERN);
        BigDecimal totalShareCount = extractPatternValue(rawLines, SHARE_COUNT_PATTERN);

        List<ParsedHoldingDto> rawHoldings = extractHoldings(rawLines, normLines, totalNetAssetValue);
        List<ParsedHoldingDto> holdings = HoldingConsolidator.consolidate(rawHoldings);

        log.debug("[IsPortfoyPdfParser] Fon='{}', Tarih={}, TNV={}, Holding={}",
                fundCode, reportDate, totalNetAssetValue, holdings.size());

        return ParsedPortfolioReportDto.builder()
                .fundCode(fundCode != null ? fundCode.toUpperCase(Locale.ROOT) : "TTE")
                .reportDate(reportDate)
                .totalNetAssetValue(totalNetAssetValue)
                .stockRatio(stockRatio)
                .viopCashRatio(viopCashRatio)
                .unitSharePrice(unitSharePrice)
                .totalShareCount(totalShareCount)
                .holdings(holdings)
                .build();
    }

    private BigDecimal extractTnv(List<String> rawLines) {
        for (String line : rawLines) {
            Matcher matcher = TNV_PATTERN.matcher(line);
            if (matcher.find()) {
                BigDecimal tnv = PdfParsingUtils.parseEnglishDecimal(matcher.group(1));
                if (tnv.compareTo(BigDecimal.ZERO) > 0) {
                    return tnv;
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private BigDecimal extractPatternValue(List<String> rawLines, Pattern pattern) {
        for (String line : rawLines) {
            Matcher matcher = pattern.matcher(line);
            if (matcher.find()) {
                BigDecimal val = PdfParsingUtils.parseEnglishDecimal(matcher.group(1));
                if (val.compareTo(BigDecimal.ZERO) > 0) {
                    return val;
                }
            }
        }
        return null;
    }

    private BigDecimal extractRatio(List<String> rawLines, List<String> normLines, String keyword) {
        int limit = Math.min(rawLines.size(), 60);
        for (int i = 0; i < limit; i++) {
            String norm = normLines.get(i);
            if (norm.contains(keyword) && (norm.contains("%") || rawLines.get(i).contains("."))) {
                String[] tokens = rawLines.get(i).trim().split("\\s+");
                for (int t = tokens.length - 1; t >= 0; t--) {
                    if (tokens[t].contains(".") || tokens[t].contains("%")) {
                        BigDecimal ratio = PdfParsingUtils.parsePercentage(tokens[t], false);
                        if (ratio.compareTo(BigDecimal.ZERO) > 0 && ratio.compareTo(BigDecimal.valueOf(2)) <= 0) {
                            return ratio;
                        }
                    }
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private List<ParsedHoldingDto> extractHoldings(List<String> rawLines, List<String> normLines, BigDecimal tnv) {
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

            if (norm.contains("PORTFOY DEGERI TABLOSU") || norm.contains("PORTFOY DAGILIMI")) {
                inHoldingsTable = true;
                continue;
            }
            if (!inHoldingsTable) {
                continue;
            }

            if (norm.contains("FON TOPLAM DEGERI")
                    || norm.contains("FON PORTFOY DEGERI:")
                    || norm.contains("IV-FON")
                    || norm.contains("IV - FON")
                    || norm.contains("IV. FON")
                    || norm.contains("ODUNC PAY")
                    || norm.contains("ODUNC ISLEMLERI")) {
                break;
            }

            if (isHeaderOrSummaryLine(norm)) {
                continue;
            }

            boolean hasMonetaryData = countMonetaryTokens(trimmed) >= 2;
            if (!hasMonetaryData) {
                if (norm.contains("PAYLAR") || norm.contains("HISSE SENET")) {
                    currentSection = AssetClass.EQUITY;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("TUREV") || norm.contains("VIOP")) {
                    currentSection = AssetClass.VIOP;
                    inShortSubsection = norm.contains("KISA") || norm.contains("SHORT");
                    continue;
                } else if (norm.contains("TERS REPO") || norm.contains("PARA PIYASASI") || norm.contains("TAKASBANK")) {
                    currentSection = AssetClass.DEPOSIT;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("TAHVIL") || norm.contains("BONO")) {
                    currentSection = AssetClass.BOND;
                    inShortSubsection = false;
                    continue;
                } else if (norm.contains("FON KATILMA")) {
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

            ParsedHoldingDto holding = parseLine(rawLines, normLines, i, currentSection, inShortSubsection, tnv);
            if (holding != null) {
                results.add(holding);
            }
        }
        return results;
    }

    private ParsedHoldingDto parseLine(List<String> rawLines, List<String> normLines, int currentIndex,
                                       AssetClass sectionHint, boolean inShortSubsection, BigDecimal tnv) {
        String line = rawLines.get(currentIndex).trim();
        String normLine = normLines.get(currentIndex);
        String[] tokens = line.split("\\s+");
        if (tokens.length < 4) {
            return null;
        }

        String tickerCandidate = resolveTicker(tokens[0], normLine);
        if (tickerCandidate == null) {
            return null;
        }

        Optional<String> isinOpt = PdfParsingUtils.extractIsin(line);
        if (isinOpt.isEmpty()) {
            for (int k = 1; k <= 10 && currentIndex + k < rawLines.size(); k++) {
                String nextNorm = normLines.get(currentIndex + k);
                if (nextNorm.startsWith("TOPLAM") || nextNorm.contains("PORTFOY") || nextNorm.contains("GRUP TOPLAM")) {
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

        List<NumberToken> numTokens = extractEnglishNumberTokens(tokens);
        if (numTokens.isEmpty()) {
            return null;
        }

        // Sağdan sola sondaki yüzde sütunları (GRUP%, FPD%, FTD%); en sağdaki FTD% olarak alınır.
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

        // Yüzde sütunlarının hemen solundaki totalValue sütununu bulmak için sondaki yüzdeler atlanır.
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
        BigDecimal nominalAmount = valueEndExclusive >= 2 ? numTokens.get(0).value : BigDecimal.ZERO;
        BigDecimal unitCost = valueEndExclusive >= 4 ? numTokens.get(1).value : BigDecimal.ZERO;
        BigDecimal reportPrice = valueEndExclusive >= 4 ? numTokens.get(2).value : BigDecimal.ZERO;

        if (nominalAmount.compareTo(BigDecimal.ZERO) != 0 && reportPrice.compareTo(BigDecimal.ZERO) == 0
                && totalValue.compareTo(BigDecimal.ZERO) != 0) {
            reportPrice = totalValue.abs().divide(nominalAmount.abs(), 6, RoundingMode.HALF_UP);
        }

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

    private List<NumberToken> extractEnglishNumberTokens(String[] tokens) {
        List<NumberToken> result = new ArrayList<>();
        for (String token : tokens) {
            if (LONG_INT_PATTERN.matcher(token).matches() || DATE_TOKEN_PATTERN.matcher(token).matches()) {
                continue;
            }
            if (ENGLISH_NUMBER_TOKEN.matcher(token).matches()) {
                BigDecimal val = PdfParsingUtils.parseEnglishDecimal(token);
                int dotIdx = token.lastIndexOf('.');
                int decimals = dotIdx >= 0 ? token.replaceAll("[^0-9.]", "").length() - token.replaceAll("[^0-9.]", "").lastIndexOf('.') - 1 : 0;
                result.add(new NumberToken(val, Math.max(0, decimals)));
            }
        }
        return result;
    }

    private int countMonetaryTokens(String line) {
        int count = 0;
        for (String token : line.split("\\s+")) {
            if (!LONG_INT_PATTERN.matcher(token).matches()
                    && !DATE_TOKEN_PATTERN.matcher(token).matches()
                    && ENGLISH_NUMBER_TOKEN.matcher(token).matches()) {
                count++;
            }
        }
        return count;
    }

    private boolean looksLikeNewHoldingRow(String line) {
        String[] tokens = line.trim().split("\\s+");
        return tokens.length >= 4 && countMonetaryTokens(line) >= 3;
    }

    private boolean isHeaderOrSummaryLine(String norm) {
        return norm.startsWith("MENKUL KIYMET")
                || norm.contains("TOPLAM")
                || norm.contains("FON PORTFOY")
                || norm.contains("FON TOPLAM")
                || norm.contains("BIRIM ALIS")
                || norm.contains("RAYIC DEGER")
                || norm.contains("HAZIR DEGER")
                || norm.contains("ALACAKLAR")
                || norm.contains("BORCLAR");
    }

    private record NumberToken(BigDecimal value, int decimalPlaces) {
    }
}
