package com.fonmap.infrastructure.parser.util;

import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.parser.dto.ParsedHoldingDto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Aynı menkul kıymete ait çoklu alım/T+2 lotlarını birleştirir, negatif takas satırlarını netleştirir,
 * sıfırlanan pozisyonları eler ve temiz enstrüman unvanlarını ayıklar.
 */
public final class HoldingConsolidator {

    private static final BigDecimal ZERO_WEIGHT_EPSILON = new BigDecimal("0.00005");

    private static final Pattern LONG_ID_PATTERN = Pattern.compile("\\b\\d{10,}\\b");
    private static final Pattern DATE_TOKEN_PATTERN = Pattern.compile("\\b\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}\\b");
    private static final Pattern NUMBER_TOKEN_PATTERN = Pattern.compile("^\\(?-?[0-9][0-9.,]*\\)?%?$");

    public static final Set<String> INVALID_TICKERS = Set.of(
            "GRUP", "TOPLAM", "GENEL", "VADEY", "VADEYE", "FON", "PORTFOY", "PORTFOYU",
            "BORCLAR", "ALACAKLAR", "HAZIR", "NOMINAL", "MENKUL", "HISSE", "CALACAKLAR",
            "EBORLAR", "ALCATEL"
    );

    private HoldingConsolidator() {
    }

    public static List<ParsedHoldingDto> consolidate(List<ParsedHoldingDto> rawHoldings) {
        if (rawHoldings == null || rawHoldings.isEmpty()) {
            return List.of();
        }

        Map<String, Accumulator> grouped = new LinkedHashMap<>();
        for (ParsedHoldingDto item : rawHoldings) {
            if (item == null || item.getTicker() == null || item.getTicker().isBlank()) {
                continue;
            }
            String rawTicker = item.getTicker().trim().toUpperCase(Locale.ROOT);
            final String ticker = rawTicker.length() > 20 ? rawTicker.substring(0, 20) : rawTicker;
            if (INVALID_TICKERS.contains(ticker) || ticker.length() < 2 || ticker.matches("^\\d+$")) {
                continue;
            }

            AssetClass assetClass = item.getAssetClassHint() != null ? item.getAssetClassHint() : AssetClass.EQUITY;
            String key = ticker + "|" + assetClass.name();
            grouped.computeIfAbsent(key, k -> new Accumulator(ticker, assetClass)).add(item);
        }

        List<ParsedHoldingDto> result = new ArrayList<>();
        for (Accumulator acc : grouped.values()) {
            ParsedHoldingDto built = acc.buildIfNonZero();
            if (built != null) {
                result.add(built);
            }
        }
        return result;
    }

    public static String cleanExtractedSecurityName(String rawLine, String ticker, String isinCode) {
        if (rawLine == null || rawLine.isBlank()) {
            return ticker != null ? ticker : "";
        }
        String cleaned = LONG_ID_PATTERN.matcher(rawLine).replaceAll(" ");
        cleaned = DATE_TOKEN_PATTERN.matcher(cleaned).replaceAll(" ");
        if (isinCode != null && !isinCode.isBlank()) {
            cleaned = cleaned.replace(isinCode, " ");
        }

        String[] tokens = cleaned.trim().split("\\s+");
        StringBuilder nameBuilder = new StringBuilder();
        boolean skippedLeadingTicker = false;

        for (String token : tokens) {
            if (token.isBlank()) {
                continue;
            }
            String upper = token.toUpperCase(Locale.ROOT);
            if (!skippedLeadingTicker && ticker != null && (upper.equals(ticker) || upper.equals(ticker + ".E"))) {
                skippedLeadingTicker = true;
                continue;
            }
            if ("TL".equals(upper) || "TRY".equals(upper) || "%".equals(upper)) {
                continue;
            }
            if (NUMBER_TOKEN_PATTERN.matcher(token).matches()) {
                break;
            }
            if (nameBuilder.length() > 0) {
                nameBuilder.append(' ');
            }
            nameBuilder.append(token);
            if (nameBuilder.length() >= 120) {
                break;
            }
        }

        String result = PdfParsingUtils.cleanSecurityName(nameBuilder.toString());
        if (result.isBlank()) {
            result = ticker != null ? ticker : "";
        }
        return result.length() > 255 ? result.substring(0, 255) : result;
    }

    private static final class Accumulator {
        private final String ticker;
        private final AssetClass assetClass;
        private String securityName;
        private String isinCode;
        private BigDecimal netNominal = BigDecimal.ZERO;
        private BigDecimal netTotalValue = BigDecimal.ZERO;
        private BigDecimal netWeightRatio = BigDecimal.ZERO;
        private BigDecimal weightedCostSum = BigDecimal.ZERO;
        private BigDecimal positiveNominalForCost = BigDecimal.ZERO;
        private BigDecimal reportPrice = BigDecimal.ZERO;
        private java.time.LocalDate maturityDate;
        private BigDecimal interestRate;

        private Accumulator(String ticker, AssetClass assetClass) {
            this.ticker = ticker;
            this.assetClass = assetClass;
        }

        private void add(ParsedHoldingDto item) {
            if ((securityName == null || securityName.equals(ticker)) && item.getSecurityName() != null && !item.getSecurityName().isBlank()) {
                securityName = item.getSecurityName();
            }
            if (isinCode == null && item.getIsinCode() != null && !item.getIsinCode().isBlank()) {
                isinCode = item.getIsinCode().trim().toUpperCase(Locale.ROOT);
            }
            if (maturityDate == null) {
                maturityDate = item.getMaturityDate();
            }
            if (interestRate == null) {
                interestRate = item.getInterestRate();
            }

            boolean itemShort = Boolean.TRUE.equals(item.getIsShort());
            BigDecimal sign = itemShort ? BigDecimal.valueOf(-1) : BigDecimal.ONE;

            if (item.getNominalAmount() != null) {
                BigDecimal signedNom = item.getNominalAmount().compareTo(BigDecimal.ZERO) < 0
                        ? item.getNominalAmount()
                        : item.getNominalAmount().multiply(sign);
                netNominal = netNominal.add(signedNom);

                if (signedNom.compareTo(BigDecimal.ZERO) > 0 && item.getUnitCost() != null && item.getUnitCost().compareTo(BigDecimal.ZERO) > 0) {
                    weightedCostSum = weightedCostSum.add(signedNom.multiply(item.getUnitCost()));
                    positiveNominalForCost = positiveNominalForCost.add(signedNom);
                }
            }

            if (item.getTotalValue() != null) {
                BigDecimal signedVal = item.getTotalValue().compareTo(BigDecimal.ZERO) < 0
                        ? item.getTotalValue()
                        : item.getTotalValue().multiply(sign);
                netTotalValue = netTotalValue.add(signedVal);
            }

            if (item.getWeightRatio() != null) {
                BigDecimal signedWeight = item.getWeightRatio().compareTo(BigDecimal.ZERO) < 0
                        ? item.getWeightRatio()
                        : item.getWeightRatio().multiply(sign);
                netWeightRatio = netWeightRatio.add(signedWeight);
            }

            if (item.getReportPrice() != null && item.getReportPrice().compareTo(BigDecimal.ZERO) > 0) {
                reportPrice = item.getReportPrice();
            }
        }

        private ParsedHoldingDto buildIfNonZero() {
            if (netWeightRatio.abs().compareTo(ZERO_WEIGHT_EPSILON) < 0) {
                return null;
            }

            boolean isShort = netWeightRatio.compareTo(BigDecimal.ZERO) < 0;

            BigDecimal avgCost = positiveNominalForCost.compareTo(BigDecimal.ZERO) > 0
                    ? weightedCostSum.divide(positiveNominalForCost, 6, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;

            BigDecimal absNominal = netNominal.abs();
            BigDecimal absTotalValue = netTotalValue.abs().setScale(2, RoundingMode.HALF_UP);
            BigDecimal effectivePrice = reportPrice;
            if ((effectivePrice == null || effectivePrice.compareTo(BigDecimal.ZERO) <= 0)
                    && absNominal.compareTo(BigDecimal.ZERO) > 0
                    && absTotalValue.compareTo(BigDecimal.ZERO) > 0) {
                effectivePrice = absTotalValue.divide(absNominal, 6, RoundingMode.HALF_UP);
            }

            String finalName = (securityName != null && !securityName.isBlank()) ? securityName : ticker;
            if (finalName.length() > 255) {
                finalName = finalName.substring(0, 255);
            }

            return ParsedHoldingDto.builder()
                    .ticker(ticker)
                    .securityName(finalName)
                    .isinCode(isinCode)
                    .nominalAmount(absNominal)
                    .unitCost(avgCost)
                    .reportPrice(effectivePrice)
                    .totalValue(absTotalValue)
                    .weightRatio(netWeightRatio.abs().setScale(6, RoundingMode.HALF_UP))
                    .isShort(isShort)
                    .assetClassHint(assetClass)
                    .maturityDate(maturityDate)
                    .interestRate(interestRate)
                    .build();
        }
    }
}
