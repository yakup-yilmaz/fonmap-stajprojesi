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
 * SPK Tablo III başlığı bulunmayan dikey Atlas/Deniz formatlı KAP portföy PDF'leri için ayrıştırıcı strateji.
 */
@Component
@Order(3)
@Slf4j
public class AtlasPdfParser implements PdfParserStrategy {

    public static final String STRATEGY_NAME = "ATLAS_PORTRAIT_STRATEGY";

    private static final Pattern TAKASBANK_ID_PATTERN = Pattern.compile("\\b\\d{16,30}\\b");
    private static final Pattern ENGLISH_THOUSANDS_PATTERN = Pattern.compile("\\d{1,3},\\d{3}\\.\\d{2}");
    private static final Pattern TNV_PATTERN = Pattern.compile(
            "(?:FON\\s+(?:TOPLAM|PORTF[OÖ]Y)\\s+DE[GĞ]ER[Iİ]|PORTF[OÖ]Y\\s+DE[GĞ]ER[Iİ]|NET\\s+VARLIK\\s+DE[GĞ]ER[Iİ])\\s*[:=-]?\\s*([0-9.,]+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DATE_TOKEN_PATTERN = Pattern.compile("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$");
    private static final Pattern NUMBER_TOKEN_PATTERN = Pattern.compile(
            "^\\(?-?(?:[0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]+)?|[0-9]+(?:[.,][0-9]+)?)\\)?%?$");

    @Override
    public boolean supports(String fundCode, String managerName) {
        if (managerName != null && PdfParsingUtils.normalizeTurkishAscii(managerName).contains("ATLAS PORTFOY")) {
            return true;
        }
        return fundCode != null && "DFI".equalsIgnoreCase(fundCode.trim());
    }

    @Override
    public int sniffScore(byte[] pdfContent, String textSample, boolean isLandscape) {
        if (isLandscape || textSample == null || textSample.isBlank()) {
            return 0;
        }
        String norm = PdfParsingUtils.normalizeTurkishAscii(textSample);
        if (norm.contains("III-FON PORTFOY DEGERI TABLOSU") || norm.contains("III - FON PORTFOY DEGERI TABLOSU")) {
            return 0;
        }
        int score = 20;
        if (norm.contains("ATLAS PORTFOY") || norm.contains("DENIZ PORTFOY")) {
            score += 100;
        }
        if (!TAKASBANK_ID_PATTERN.matcher(norm).find()) {
            score += 20;
        }
        if ((norm.contains("IHRAC NOMINAL") || norm.contains("PORTFOY DAGILIM RAPORU")) && !norm.contains("BIRIM ALIS")) {
            score += 40;
        }
        if (ENGLISH_THOUSANDS_PATTERN.matcher(norm).find()) {
            score += 20;
        }
        return score;
    }

    @Override
    public int sniffDocumentScore(PdfDocumentContext context) {
        if (context == null) {
            return 0;
        }
        return sniffScore(context.getPdfBytes(), context.getSniffSample(), context.isLandscape());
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
        BigDecimal stockRatio = extractRatio(rawLines, normLines, "HISSE", isTurkish);
        BigDecimal viopCashRatio = extractRatio(rawLines, normLines, "VIOP", isTurkish);

        List<ParsedHoldingDto> rawHoldings = extractHoldings(rawLines, normLines, totalNetAssetValue, isTurkish);
        List<ParsedHoldingDto> holdings = HoldingConsolidator.consolidate(rawHoldings);

        return ParsedPortfolioReportDto.builder()
                .fundCode(fundCode != null ? fundCode.toUpperCase(Locale.ROOT) : "DFI")
                .reportDate(reportDate)
                .totalNetAssetValue(totalNetAssetValue)
                .stockRatio(stockRatio)
                .viopCashRatio(viopCashRatio)
                .holdings(holdings)
                .build();
    }

    private BigDecimal extractTnv(List<String> rawLines, NumberLocale locale) {
        for (String line : rawLines) {
            Matcher matcher = TNV_PATTERN.matcher(line);
            if (matcher.find()) {
                BigDecimal tnv = locale != NumberLocale.UNKNOWN
                        ? PdfParsingUtils.parseDecimal(matcher.group(1), locale)
                        : PdfParsingUtils.parseAutoDecimal(matcher.group(1));
                if (tnv.compareTo(BigDecimal.ZERO) > 0) {
                    return tnv;
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private BigDecimal extractRatio(List<String> rawLines, List<String> normLines, String keyword, boolean isTurkish) {
        int limit = Math.min(rawLines.size(), 60);
        for (int i = 0; i < limit; i++) {
            String norm = normLines.get(i);
            if (norm.contains(keyword) && (norm.contains("%") || rawLines.get(i).contains(".") || rawLines.get(i).contains(","))) {
                String[] tokens = rawLines.get(i).trim().split("\\s+");
                for (int t = tokens.length - 1; t >= 0; t--) {
                    if (tokens[t].contains(".") || tokens[t].contains(",") || tokens[t].contains("%")) {
                        BigDecimal ratio = PdfParsingUtils.parsePercentage(tokens[t], isTurkish);
                        if (ratio.compareTo(BigDecimal.ZERO) > 0 && ratio.compareTo(BigDecimal.valueOf(2)) <= 0) {
                            return ratio;
                        }
                    }
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private List<ParsedHoldingDto> extractHoldings(List<String> rawLines, List<String> normLines,
                                                   BigDecimal tnv, boolean isTurkish) {
        List<ParsedHoldingDto> results = new ArrayList<>();
        AssetClass currentSection = AssetClass.EQUITY;
        boolean inHoldingsTable = false;

        for (int i = 0; i < rawLines.size(); i++) {
            String trimmed = rawLines.get(i).trim();
            if (trimmed.isBlank()) {
                continue;
            }
            String norm = normLines.get(i);

            if (norm.contains("PORTFOY DEGERI TABLOSU") || norm.contains("HISSE SENETLERI")) {
                inHoldingsTable = true;
                if (!norm.contains("HISSE SENETLERI")) {
                    continue;
                }
            }
            if (!inHoldingsTable) {
                continue;
            }

            if (norm.contains("FON TOPLAM DEGERI")
                    || norm.contains("IV-FON")
                    || norm.contains("IV - FON")
                    || norm.contains("IV. FON")
                    || norm.contains("VII-PORTFOY")
                    || norm.contains("PORTFOYDEN SATIS")) {
                break;
            }

            if (isHeaderOrSummaryLine(norm)) {
                continue;
            }

            boolean hasMonetaryData = countNumericTokens(trimmed) >= 2;
            if (!hasMonetaryData) {
                if (norm.contains("HISSE SENETLERI") || norm.contains("PAYLAR")) {
                    currentSection = AssetClass.EQUITY;
                    continue;
                } else if (norm.contains("TUREV") || norm.contains("VIOP") || norm.contains("VARANT")) {
                    currentSection = AssetClass.VIOP;
                    continue;
                } else if (norm.contains("TERS REPO") || norm.contains("PARA PIYASASI")
                        || norm.contains("TAKASBANK") || norm.contains("MEVDUAT")) {
                    currentSection = AssetClass.DEPOSIT;
                    continue;
                } else if (norm.contains("TAHVIL") || norm.contains("BONO") || norm.contains("KIRA SERTIFIKA")) {
                    currentSection = AssetClass.BOND;
                    continue;
                } else if (norm.contains("FON KATILMA") || norm.contains("KATILMA BELGESI")) {
                    currentSection = AssetClass.FUND;
                    continue;
                }
            }

            ParsedHoldingDto holding = parseLine(rawLines, normLines, i, currentSection, tnv, isTurkish);
            if (holding != null) {
                results.add(holding);
            }
        }
        return results;
    }

    private ParsedHoldingDto parseLine(List<String> rawLines, List<String> normLines, int currentIndex,
                                       AssetClass sectionHint, BigDecimal tnv, boolean isTurkish) {
        String line = rawLines.get(currentIndex).trim();
        String normLine = normLines.get(currentIndex);
        String[] tokens = line.split("\\s+");
        if (tokens.length < 3) {
            return null;
        }

        String tickerCandidate = resolveTicker(tokens[0], normLine);
        if (tickerCandidate == null) {
            return null;
        }

        Optional<String> isinOpt = PdfParsingUtils.extractIsin(line);
        if (isinOpt.isEmpty()) {
            for (int k = 1; k <= 6 && currentIndex + k < rawLines.size(); k++) {
                String nextNorm = normLines.get(currentIndex + k);
                if (nextNorm.startsWith("TOPLAM") || nextNorm.contains("PORTFOY")) {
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

        List<String> numericStrings = new ArrayList<>();
        List<BigDecimal> numbers = new ArrayList<>();
        for (String token : tokens) {
            if (DATE_TOKEN_PATTERN.matcher(token).matches()) {
                continue;
            }
            if (NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                BigDecimal val = isTurkish
                        ? PdfParsingUtils.parseTurkishDecimal(token)
                        : PdfParsingUtils.parseEnglishDecimal(token);
                numericStrings.add(token);
                numbers.add(val);
            }
        }

        if (numbers.isEmpty()) {
            return null;
        }

        BigDecimal totalValue = BigDecimal.ZERO;
        BigDecimal nominalAmount = BigDecimal.ZERO;
        BigDecimal unitCost = BigDecimal.ZERO;
        BigDecimal reportPrice = BigDecimal.ZERO;

        int weightIdx = -1;
        BigDecimal rawWeightToken = null;
        boolean hasPercentSign = false;
        for (int idx = numbers.size() - 1; idx >= Math.max(0, numbers.size() - 3); idx--) {
            BigDecimal candidate = numbers.get(idx);
            if (candidate.compareTo(BigDecimal.ZERO) != 0 && candidate.abs().compareTo(BigDecimal.valueOf(100)) <= 0) {
                weightIdx = idx;
                rawWeightToken = candidate;
                hasPercentSign = numericStrings.get(idx).contains("%");
                break;
            }
        }

        int valueEnd = weightIdx > 0 ? weightIdx : numbers.size();
        if (valueEnd >= 2) {
            nominalAmount = numbers.get(0);
            totalValue = numbers.get(valueEnd - 1);
            if (nominalAmount.compareTo(BigDecimal.ZERO) != 0 && totalValue.compareTo(BigDecimal.ZERO) != 0) {
                reportPrice = totalValue.abs().divide(nominalAmount.abs(), 6, RoundingMode.HALF_UP);
                unitCost = reportPrice;
            }
        } else if (valueEnd == 1) {
            totalValue = numbers.get(0);
        }

        BigDecimal weightRatio = resolveFractionOrPercentageWeight(rawWeightToken, hasPercentSign, totalValue, tnv);
        if (weightRatio == null || (weightRatio.compareTo(BigDecimal.ZERO) == 0 && totalValue.compareTo(BigDecimal.ZERO) == 0)) {
            return null;
        }

        boolean isShort = nominalAmount.compareTo(BigDecimal.ZERO) < 0
                || totalValue.compareTo(BigDecimal.ZERO) < 0
                || weightRatio.compareTo(BigDecimal.ZERO) < 0;

        AssetClass effectiveClass = ("MEVDUAT".equals(tickerCandidate) || normLine.contains("MEVDUAT")
                || normLine.contains("TERS REPO") || normLine.contains("TAKASBANK"))
                ? AssetClass.DEPOSIT
                : sectionHint;

        String securityName = HoldingConsolidator.cleanExtractedSecurityName(line, tickerCandidate, isinCode);

        return ParsedHoldingDto.builder()
                .ticker(tickerCandidate)
                .securityName(securityName)
                .isinCode(isinCode)
                .nominalAmount(nominalAmount)
                .unitCost(unitCost)
                .reportPrice(reportPrice.abs())
                .totalValue(totalValue)
                .weightRatio(weightRatio)
                .isShort(isShort)
                .assetClassHint(effectiveClass)
                .build();
    }

    /**
     * Atlas raporları ağırlığı yüzde yerine kesirli oran (ör. 0.051588 = %5.16) olarak basabildiği için ölçeği çözümler.
     */
    private BigDecimal resolveFractionOrPercentageWeight(BigDecimal rawToken, boolean hasPercentSign,
                                                         BigDecimal totalValue, BigDecimal tnv) {
        if (rawToken == null) {
            if (tnv != null && tnv.compareTo(BigDecimal.ZERO) > 0 && totalValue.compareTo(BigDecimal.ZERO) != 0) {
                return totalValue.divide(tnv, 6, RoundingMode.HALF_UP);
            }
            return null;
        }
        if (hasPercentSign) {
            return rawToken.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
        }

        BigDecimal asFraction = rawToken.setScale(6, RoundingMode.HALF_UP);
        BigDecimal asPercentage = rawToken.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);

        if (tnv != null && tnv.compareTo(BigDecimal.ZERO) > 0 && totalValue.compareTo(BigDecimal.ZERO) != 0) {
            BigDecimal theoretical = totalValue.divide(tnv, 6, RoundingMode.HALF_UP);
            BigDecimal fracDiff = asFraction.subtract(theoretical).abs();
            BigDecimal pctDiff = asPercentage.subtract(theoretical).abs();
            return fracDiff.compareTo(pctDiff) <= 0 ? asFraction : asPercentage;
        }

        return rawToken.abs().compareTo(BigDecimal.ONE) <= 0 ? asFraction : asPercentage;
    }

    private String resolveTicker(String firstToken, String normLine) {
        if (normLine.contains("VADELI MEVDUAT") || normLine.startsWith("MEVDUAT ") || normLine.contains("MEVDUAT TL")) {
            return "MEVDUAT";
        }
        String raw = firstToken.trim().toUpperCase(Locale.ROOT).replaceAll("\\.E$", "");
        String candidate = raw.replaceAll("[^A-Z0-9_]", "");
        if (candidate.length() < 2 || candidate.matches("^\\d+$") || HoldingConsolidator.INVALID_TICKERS.contains(candidate)) {
            return null;
        }
        return candidate;
    }

    private int countNumericTokens(String line) {
        int count = 0;
        for (String token : line.split("\\s+")) {
            if (!DATE_TOKEN_PATTERN.matcher(token).matches() && NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                count++;
            }
        }
        return count;
    }

    private boolean isHeaderOrSummaryLine(String norm) {
        return norm.startsWith("MENKUL KIYMET")
                || norm.contains("TOPLAM")
                || norm.contains("FON PORTFOY")
                || norm.contains("FON TOPLAM")
                || norm.contains("BIRIM ALIS")
                || norm.contains("RAYIC DEGER")
                || norm.contains("NOMINAL DEGER")
                || norm.contains("IHRAC NOMINAL")
                || norm.contains("HAZIR DEGER")
                || norm.contains("ALACAKLAR")
                || norm.contains("BORCLAR");
    }
}
