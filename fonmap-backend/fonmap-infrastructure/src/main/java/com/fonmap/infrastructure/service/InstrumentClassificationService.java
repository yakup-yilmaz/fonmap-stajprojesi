package com.fonmap.infrastructure.service;

import com.fonmap.domain.enums.AssetClass;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sembol, ISIN ve unvan desenlerine göre finansal enstrümanları (döviz, para piyasası/repo,
 * tahvil/bono, VİOP dayanak varlık ve BIST hisse) sınıflandıran merkezi yönlendirme servisi.
 */
@Component
public class InstrumentClassificationService {

    private static final Set<String> FX_SYMBOLS = Set.of(
            "USD", "EUR", "GBP", "CHF", "JPY",
            "USDTRY", "EURTRY", "GBPTRY", "CHFTRY", "JPYTRY",
            "USD/TRY", "EUR/TRY", "GBP/TRY", "CHF/TRY", "JPY/TRY"
    );

    private static final Set<String> EXACT_MONEY_MARKET_SYMBOLS = Set.of(
            "REPO", "FAIZ", "TRY_REPO", "OVERNIGHT", "OVERNIGHT_REPO", "POLICY_RATE",
            "TMM", "BPP", "TPP", "PPF", "MEVDUAT", "NAKIT", "CASH", "TL", "TRY"
    );

    private static final Pattern BOND_ISIN_PATTERN = Pattern.compile(
            "^(?:TR[FTPSKBDQM][A-Z0-9_]{6,}|XS[A-Z0-9]{10}|US900123[A-Z0-9]{4})$");
    private static final Pattern VIOP_OPTION_PATTERN = Pattern.compile("^O_([A-Z0-9]+?)[EA]\\d{4}[CP].*$");
    private static final Pattern VIOP_FUTURES_SUFFIXED_PATTERN = Pattern.compile("^F_([A-Z0-9]+?)E?\\d{4}(?:[A-Z]\\d)?$");
    private static final Pattern VIOP_2_DIGIT_EXPIRY = Pattern.compile("^[FO]_([A-Z0-9]+?)\\d{2}$");
    private static final Set<String> INDEX_UNDERLYINGS = Set.of("XU030", "XU100", "XBANK", "XLBNK", "XUSIN");

    public boolean isFx(String symbol) {
        return isFx(symbol, null);
    }

    public boolean isFx(String symbol, AssetClass assetClass) {
        if (assetClass == AssetClass.FX) {
            return true;
        }
        if (symbol == null || symbol.isBlank()) {
            return false;
        }
        String normalized = normalizeAsciiUpper(symbol);
        if (normalized.endsWith("=X")) {
            normalized = normalized.substring(0, normalized.length() - 2);
        }
        return FX_SYMBOLS.contains(normalized);
    }

    public boolean isMoneyMarketOrRepo(String symbol) {
        return isMoneyMarketOrRepo(symbol, null, null);
    }

    public boolean isMoneyMarketOrRepo(String symbol, AssetClass assetClass, String title) {
        if (assetClass == AssetClass.BOND) {
            return false;
        }
        if (assetClass == AssetClass.DEPOSIT) {
            return true;
        }

        String upperTitle = normalizeAsciiUpper(title);
        boolean isCoveredBondTitle = upperTitle.contains("IPOTEK TEMINATLI")
                || upperTitle.contains("VARLIK TEMINATLI");
        if (!upperTitle.isEmpty() && !isCoveredBondTitle && (
                upperTitle.contains("TEMINAT")
                        || upperTitle.contains("TAKASBANK")
                        || upperTitle.contains("PARA PIYASASI")
                        || upperTitle.contains("TERS REPO")
                        || upperTitle.contains("T.REPO")
                        || upperTitle.contains("T. REPO")
                        || upperTitle.contains("BIST REPO")
                        || upperTitle.contains("GECELIK REPO")
                        || upperTitle.contains("MEVDUAT")
                        || upperTitle.contains("KATILMA HESABI"))) {
            return true;
        }

        if (symbol == null || symbol.isBlank()) {
            return false;
        }
        String upperSymbol = normalizeAsciiUpper(symbol);
        if (BOND_ISIN_PATTERN.matcher(upperSymbol).matches()) {
            return false;
        }
        if (EXACT_MONEY_MARKET_SYMBOLS.contains(upperSymbol)) {
            return true;
        }
        return upperSymbol.contains("REPO")
                || upperSymbol.contains("MEVDUAT")
                || upperSymbol.contains("FAIZ")
                || upperSymbol.contains("TAKASBANK")
                || upperSymbol.contains("TEMINAT");
    }

    public boolean isBond(String symbol) {
        return isBond(symbol, null, null);
    }

    public boolean isBond(String symbol, AssetClass assetClass, String title) {
        if (assetClass == AssetClass.BOND) {
            return true;
        }
        if (assetClass == AssetClass.DEPOSIT || assetClass == AssetClass.EQUITY
                || assetClass == AssetClass.FX || assetClass == AssetClass.VIOP) {
            return false;
        }
        if (symbol != null && !symbol.isBlank()) {
            String upperSymbol = normalizeAsciiUpper(symbol);
            if (BOND_ISIN_PATTERN.matcher(upperSymbol).matches()) {
                return true;
            }
        }
        String upperTitle = normalizeAsciiUpper(title);
        if (!upperTitle.isEmpty() && !isMoneyMarketOrRepo(symbol, assetClass, title)) {
            return upperTitle.contains("TAHVIL")
                    || upperTitle.contains("BONO")
                    || upperTitle.contains("KIRA SERTIFIKASI")
                    || upperTitle.contains("SUKUK")
                    || upperTitle.contains("EUROBOND");
        }
        return false;
    }

    public boolean isViopDerivative(String symbol, AssetClass assetClass, String title) {
        if (isMoneyMarketOrRepo(symbol, assetClass, title) || isBond(symbol, assetClass, title)) {
            return false;
        }
        if (assetClass == AssetClass.VIOP) {
            return true;
        }
        if (symbol == null || symbol.isBlank()) {
            return false;
        }
        String upperSymbol = normalizeAsciiUpper(symbol);
        return upperSymbol.startsWith("F_") || upperSymbol.startsWith("O_") || upperSymbol.equals("VIOP");
    }

    public String extractUnderlyingTicker(String viopTicker, String title) {
        if (viopTicker == null || viopTicker.isBlank()) {
            return null;
        }
        String clean = normalizeAsciiUpper(viopTicker);
        if (!clean.startsWith("F_") && !clean.startsWith("O_")) {
            return null;
        }
        String remainder = clean.substring(2);
        if (remainder.isBlank()) {
            return null;
        }
        if (INDEX_UNDERLYINGS.contains(remainder)) {
            return remainder;
        }
        Matcher opt = VIOP_OPTION_PATTERN.matcher(clean);
        if (opt.matches()) {
            return opt.group(1);
        }
        Matcher fut = VIOP_FUTURES_SUFFIXED_PATTERN.matcher(clean);
        if (fut.matches()) {
            return fut.group(1);
        }
        Matcher m2 = VIOP_2_DIGIT_EXPIRY.matcher(clean);
        if (m2.matches()) {
            return m2.group(1);
        }
        return remainder;
    }

    public boolean isNonPriceDriftedAsset(String symbol, AssetClass assetClass, String title) {
        return assetClass == AssetClass.DEPOSIT
                || assetClass == AssetClass.BOND
                || assetClass == AssetClass.FUND
                || isMoneyMarketOrRepo(symbol, assetClass, title)
                || isBond(symbol, assetClass, title);
    }

    public boolean isNonTradableForEquityHistory(String symbol, AssetClass assetClass, String title) {
        return assetClass == AssetClass.FUND
                || isMoneyMarketOrRepo(symbol, assetClass, title)
                || isBond(symbol, assetClass, title);
    }

    public static String normalizeSymbolKey(String rawSymbol) {
        if (rawSymbol == null) {
            return "";
        }
        String upper = rawSymbol.trim().toUpperCase(Locale.ROOT);
        if (upper.endsWith(".IS")) {
            return upper.substring(0, upper.length() - 3);
        }
        if (upper.endsWith("=X")) {
            return upper.substring(0, upper.length() - 2);
        }
        return upper;
    }

    public static String normalizeAsciiUpper(String input) {
        if (input == null) {
            return "";
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            switch (c) {
                case 'İ', 'ı', 'i', 'I' -> sb.append('I');
                case 'Ş', 'ş' -> sb.append('S');
                case 'Ğ', 'ğ' -> sb.append('G');
                case 'Ü', 'ü' -> sb.append('U');
                case 'Ö', 'ö' -> sb.append('O');
                case 'Ç', 'ç' -> sb.append('C');
                default -> sb.append(Character.toUpperCase(c));
            }
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }
}
