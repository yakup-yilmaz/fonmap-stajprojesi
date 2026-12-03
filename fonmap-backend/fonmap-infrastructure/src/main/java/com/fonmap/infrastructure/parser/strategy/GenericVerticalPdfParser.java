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
import java.util.regex.Pattern;

/**
 * Standart dışı dikey KAP portföy dağılım raporları için genel amaçlı yedek ayrıştırıcı strateji.
 */
@Component
@Order(4)
@Slf4j
public class GenericVerticalPdfParser implements PdfParserStrategy {

    public static final String STRATEGY_NAME = "GENERIC_VERTICAL_STRATEGY";

    private static final Pattern DATE_TOKEN_PATTERN = Pattern.compile("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$");
    private static final Pattern NUMBER_TOKEN_PATTERN = Pattern.compile(
            "^\\(?-?(?:[0-9]{1,3}(?:[.,][0-9]{3})*(?:[.,][0-9]+)?|[0-9]+(?:[.,][0-9]+)?)\\)?%?$");

    @Override
    public boolean supports(String fundCode, String managerName) {
        return false;
    }

    @Override
    public int sniffScore(byte[] pdfContent, String textSample, boolean isLandscape) {
        if (isLandscape || textSample == null || textSample.isBlank()) {
            return 0;
        }
        String norm = PdfParsingUtils.normalizeTurkishAscii(textSample);
        if (norm.contains("III-FON PORTFOY DEGERI TABLOSU") || norm.contains("III - FON PORTFOY DEGERI TABLOSU")) {
            return 10;
        }
        if (norm.contains("IS PORTFOY") || norm.contains("ATLAS PORTFOY")) {
            return 25;
        }
        int score = 0;
        if (norm.contains("PORTFOY DEGERI") || norm.contains("PORTFOY DAGILIM")) {
            score += 30;
        }
        if (norm.contains("MENKUL KIYMET") || norm.contains("FON PORTFOY")) {
            score += 20;
        }
        if (norm.contains("NOMINAL") || norm.contains("RAYIC")) {
            score += 15;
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

        LocalDate reportDate = ReportDateExtractor.extract(context);
        BigDecimal totalNetAssetValue = extractTnv(rawLines, normLines, locale);
        BigDecimal stockRatio = extractRatio(rawLines, normLines, "HISSE SENEDI", locale);
        if (stockRatio == null) {
            stockRatio = extractRatio(rawLines, normLines, "PAY", locale);
        }
        BigDecimal viopCashRatio = extractRatio(rawLines, normLines, "VIOP", locale);

        List<ParsedHoldingDto> rawHoldings = extractHoldings(rawLines, normLines, totalNetAssetValue, locale);
        List<ParsedHoldingDto> holdings = HoldingConsolidator.consolidate(rawHoldings);

        return ParsedPortfolioReportDto.builder()
                .fundCode(fundCode != null ? fundCode.toUpperCase(Locale.ROOT) : "UNKNOWN")
                .reportDate(reportDate)
                .totalNetAssetValue(totalNetAssetValue)
                .stockRatio(stockRatio)
                .viopCashRatio(viopCashRatio)
                .holdings(holdings)
                .build();
    }

    private List<ParsedHoldingDto> extractHoldings(List<String> rawLines, List<String> normLines,
                                                   BigDecimal tnv, NumberLocale locale) {
        List<ParsedHoldingDto> results = new ArrayList<>();
        boolean inHoldingsTable = false;
        AssetClass currentSection = AssetClass.EQUITY;

        for (int i = 0; i < rawLines.size(); i++) {
            String line = rawLines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String norm = normLines.get(i);

            if (norm.contains("PORTFOY DEGERI") || norm.contains("PORTFOY DAGILIMI") || norm.contains("MENKUL KIYMET")) {
                inHoldingsTable = true;
                continue;
            }

            if (inHoldingsTable && (norm.contains("FON TOPLAM DEGERI TABLOSU") || norm.contains("IV-FON"))) {
                break;
            }

            if (!inHoldingsTable) {
                if (looksLikeHoldingLine(line)) {
                    inHoldingsTable = true;
                } else {
                    continue;
                }
            }

            if (isHeaderOrSummaryLine(norm)) {
                continue;
            }

            boolean hasMonetaryData = countNumericTokens(line) >= 2;
            if (!hasMonetaryData) {
                if (norm.contains("HISSE SENED") || norm.contains("PAYLAR") || norm.contains("HISSELER")) {
                    currentSection = AssetClass.EQUITY;
                    continue;
                } else if (norm.contains("VIOP") || norm.contains("TUREV")) {
                    currentSection = AssetClass.VIOP;
                    continue;
                } else if (norm.contains("TERS REPO") || norm.contains("REPO") || norm.contains("PARA PIYASASI") || norm.contains("BPP")) {
                    currentSection = AssetClass.DEPOSIT;
                    continue;
                } else if (norm.contains("TAHVIL") || norm.contains("BONO") || norm.contains("KIRA SERTIFIKA")) {
                    currentSection = AssetClass.BOND;
                    continue;
                }
            }

            ParsedHoldingDto holding = parseLine(line, norm, currentSection, tnv, locale);
            if (holding != null) {
                results.add(holding);
            }
        }
        return results;
    }

    private ParsedHoldingDto parseLine(String line, String normLine, AssetClass sectionHint,
                                       BigDecimal tnv, NumberLocale locale) {
        String[] tokens = line.split("\\s+");
        if (tokens.length < 3) {
            return null;
        }

        String first = tokens[0].toUpperCase(Locale.ROOT).replaceAll("\\.E$", "").replaceAll("[^A-Z0-9_]", "");
        if ((first.length() < 2 || first.matches("^\\d+$")) && tokens.length > 3 && tokens[0].matches("^\\d+$")) {
            first = tokens[1].toUpperCase(Locale.ROOT).replaceAll("\\.E$", "").replaceAll("[^A-Z0-9_]", "");
        }
        if (first.length() < 2 || first.matches("^\\d+$") || HoldingConsolidator.INVALID_TICKERS.contains(first)) {
            return null;
        }

        Optional<String> isinOpt = PdfParsingUtils.extractIsin(line);
        String isinCode = isinOpt.orElse(null);

        AssetClass effectiveClass = sectionHint;
        if (first.startsWith("F_") || first.startsWith("O_") || normLine.contains("VIOP")) {
            effectiveClass = AssetClass.VIOP;
        } else if (normLine.contains("BPP") || normLine.contains("REPO") || normLine.contains("TAKASBANK") || normLine.contains("MEVDUAT")) {
            effectiveClass = AssetClass.DEPOSIT;
        } else if (normLine.contains("BONO") || normLine.contains("TAHVIL") || first.startsWith("TRT") || first.startsWith("TRD")) {
            effectiveClass = AssetClass.BOND;
        }

        BigDecimal rawWeight = null;
        boolean hasPercentSign = false;
        BigDecimal nominalAmount = null;
        BigDecimal totalValue = null;

        for (int j = tokens.length - 1; j >= Math.max(1, tokens.length - 4); j--) {
            String token = tokens[j].trim();
            if (token.isEmpty() || token.equals("TL") || token.equals("%")
                    || DATE_TOKEN_PATTERN.matcher(token).matches()
                    || !NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                continue;
            }
            BigDecimal parsed = PdfParsingUtils.parseDecimal(token, locale);
            if (parsed.compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }
            if (rawWeight == null && parsed.abs().compareTo(BigDecimal.valueOf(100)) <= 0) {
                rawWeight = parsed;
                hasPercentSign = token.contains("%");
                continue;
            }
            if (totalValue == null) {
                totalValue = parsed;
            } else if (nominalAmount == null) {
                nominalAmount = parsed;
            }
        }

        BigDecimal weightRatio = resolveWeight(rawWeight, hasPercentSign, totalValue, tnv);
        if (weightRatio == null || weightRatio.compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }

        boolean isShort = normLine.contains("SHORT")
                || normLine.contains("KISA")
                || weightRatio.compareTo(BigDecimal.ZERO) < 0
                || (nominalAmount != null && nominalAmount.compareTo(BigDecimal.ZERO) < 0);

        BigDecimal reportPrice = BigDecimal.ONE;
        if (totalValue != null && nominalAmount != null && nominalAmount.compareTo(BigDecimal.ZERO) != 0) {
            reportPrice = totalValue.abs().divide(nominalAmount.abs(), 6, RoundingMode.HALF_UP);
        }

        String securityName = HoldingConsolidator.cleanExtractedSecurityName(line, first, isinCode);

        return ParsedHoldingDto.builder()
                .ticker(first)
                .securityName(securityName)
                .isinCode(isinCode)
                .nominalAmount(nominalAmount != null ? nominalAmount : BigDecimal.ONE)
                .totalValue(totalValue != null ? totalValue : BigDecimal.ZERO)
                .reportPrice(reportPrice)
                .weightRatio(weightRatio)
                .assetClassHint(effectiveClass)
                .isShort(isShort)
                .build();
    }

    private BigDecimal resolveWeight(BigDecimal raw, boolean hasPercentSign, BigDecimal totalValue, BigDecimal tnv) {
        if (raw == null) {
            if (tnv != null && tnv.compareTo(BigDecimal.ZERO) > 0 && totalValue != null && totalValue.compareTo(BigDecimal.ZERO) != 0) {
                return totalValue.divide(tnv, 6, RoundingMode.HALF_UP);
            }
            return null;
        }
        BigDecimal asPct = raw.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
        if (hasPercentSign || raw.abs().compareTo(BigDecimal.ONE) > 0) {
            return asPct;
        }
        if (tnv != null && tnv.compareTo(BigDecimal.ZERO) > 0 && totalValue != null && totalValue.compareTo(BigDecimal.ZERO) != 0) {
            BigDecimal theoretical = totalValue.divide(tnv, 6, RoundingMode.HALF_UP);
            return raw.subtract(theoretical).abs().compareTo(asPct.subtract(theoretical).abs()) <= 0
                    ? raw.setScale(6, RoundingMode.HALF_UP)
                    : asPct;
        }
        return asPct;
    }

    private boolean looksLikeHoldingLine(String line) {
        String[] tokens = line.trim().split("\\s+");
        if (tokens.length < 3) {
            return false;
        }
        String first = tokens[0].toUpperCase(Locale.ROOT).replaceAll("\\.E$", "").replaceAll("[^A-Z0-9_]", "");
        return first.length() >= 3 && first.length() <= 10 && !first.matches("^\\d+$") && countNumericTokens(line) >= 2;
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
        return norm.contains("NOMINAL DEGER") || norm.contains("RAYIC DEGER")
                || norm.contains("GRUP TOPLAM") || norm.contains("FON PORTFOY")
                || norm.contains("FON TOPLAM") || norm.contains("MENKUL KIYMET")
                || norm.contains("IHRACCI") || norm.contains("BILGI")
                || norm.contains("SAYFA") || norm.startsWith("TOPLAM")
                || norm.startsWith("GENEL TOPLAM") || norm.contains("HAZIR DEGER")
                || norm.contains("ALACAKLAR") || norm.contains("BORCLAR");
    }

    private BigDecimal extractTnv(List<String> rawLines, List<String> normLines, NumberLocale locale) {
        int limit = Math.min(rawLines.size(), 40);
        for (int i = 0; i < limit; i++) {
            String norm = normLines.get(i);
            if (norm.contains("FON TOPLAM DEGERI") || norm.contains("NET VARLIK DEGERI")) {
                String[] tokens = rawLines.get(i).split("\\s+");
                for (int j = tokens.length - 1; j >= 0; j--) {
                    if (NUMBER_TOKEN_PATTERN.matcher(tokens[j]).matches()) {
                        BigDecimal val = PdfParsingUtils.parseDecimal(tokens[j], locale);
                        if (val.compareTo(BigDecimal.ZERO) > 0) {
                            return val;
                        }
                    }
                }
            }
        }
        return null;
    }

    private BigDecimal extractRatio(List<String> rawLines, List<String> normLines, String keyword, NumberLocale locale) {
        int limit = Math.min(rawLines.size(), 40);
        for (int i = 0; i < limit; i++) {
            if (normLines.get(i).contains(keyword)) {
                String[] tokens = rawLines.get(i).split("\\s+");
                for (int j = tokens.length - 1; j >= 0; j--) {
                    if (NUMBER_TOKEN_PATTERN.matcher(tokens[j]).matches()) {
                        BigDecimal val = PdfParsingUtils.parseDecimal(tokens[j], locale);
                        if (val.compareTo(BigDecimal.ZERO) > 0 && val.compareTo(BigDecimal.valueOf(100)) <= 0) {
                            return val.compareTo(BigDecimal.ONE) > 0
                                    ? val.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP)
                                    : val.setScale(6, RoundingMode.HALF_UP);
                        }
                    }
                }
            }
        }
        return null;
    }
}
