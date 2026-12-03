package com.fonmap.infrastructure.service;

import com.fonmap.domain.enums.AssetClass;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InstrumentClassificationServiceTest {

    private InstrumentClassificationService classifier;

    @BeforeEach
    void setUp() {
        classifier = new InstrumentClassificationService();
    }

    @Test
    @DisplayName("BIST hissesi EUREN döviz sanılmamalı, gerçek FX kodları doğru tanınmalı")
    void shouldDistinguishEurenStockFromFxCurrencies() {
        assertFalse(classifier.isFx("EUREN", AssetClass.EQUITY));
        assertFalse(classifier.isFx("EUREN"));
        assertTrue(classifier.isFx("EUR"));
        assertTrue(classifier.isFx("EURTRY"));
        assertTrue(classifier.isFx("USDTRY=X"));
        assertTrue(classifier.isFx("USD/TRY"));
        assertTrue(classifier.isFx("GBP"));
    }

    @Test
    @DisplayName("Tahvil/Bono (BOND ve TRT... ISIN) repo/mevduat sayılmamalı")
    void shouldNotClassifyBondsAsMoneyMarketOrRepo() {
        assertTrue(classifier.isBond("TRT120826T16", AssetClass.BOND, "DEVLET TAHVİLİ"));
        assertTrue(classifier.isBond("TRT120826T16"));
        assertFalse(classifier.isMoneyMarketOrRepo("TRT120826T16", AssetClass.BOND, "DEVLET TAHVİLİ"));
        assertFalse(classifier.isMoneyMarketOrRepo("TRT120826T16"));
        assertTrue(classifier.isNonPriceDriftedAsset("TRT120826T16", AssetClass.BOND, "DEVLET TAHVİLİ"));
    }

    @Test
    @DisplayName("Çıplak VIOP kontratı türev, VIOP TEMINAT ise para piyasası sayılmalı")
    void shouldSeparateViopContractFromViopCollateral() {
        assertFalse(classifier.isMoneyMarketOrRepo("VIOP", AssetClass.VIOP, "VIOP VADELİ KONTRAT"));
        assertTrue(classifier.isViopDerivative("VIOP", AssetClass.VIOP, "VIOP VADELİ KONTRAT"));
        assertTrue(classifier.isViopDerivative("F_THYAO1026", AssetClass.VIOP, null));

        assertTrue(classifier.isMoneyMarketOrRepo("VIOP_TEMINAT", AssetClass.DEPOSIT, "VİOP Nakit Teminatı"));
        assertTrue(classifier.isMoneyMarketOrRepo("VIOP", null, "VİOP NAKİT TEMİNATI"));
        assertFalse(classifier.isViopDerivative("VIOP_TEMINAT", AssetClass.DEPOSIT, "VİOP Nakit Teminatı"));
    }

    @Test
    @DisplayName("Standart F_/O_ VİOP kontratından dayanak sembol çıkarılmalı, hardcode hack'ler olmamalı")
    void shouldExtractUnderlyingTickerGenerically() {
        assertEquals("THYAO", classifier.extractUnderlyingTicker("F_THYAO1026", null));
        assertEquals("XU030", classifier.extractUnderlyingTicker("F_XU0301026", null));
        assertEquals("USDTRY", classifier.extractUnderlyingTicker("F_USDTRY1226", null));
        assertEquals("GARAN", classifier.extractUnderlyingTicker("F_GARAN09", null));
        assertNull(classifier.extractUnderlyingTicker("AC4", null));
        assertNull(classifier.extractUnderlyingTicker("PKV", null));
    }

    @Test
    @DisplayName("Sukuk/Eurobond ISIN'leri, VİOP opsiyon/ekli vadeli kontratlar, FUND tarihçe filtresi ve ipotek teminatlı tahvil doğru sınıflandırılmalı")
    void shouldHandleSukukEurobondViopOptionsAndFundExclusion() {
        assertTrue(classifier.isBond("TRDTERVK2618"));
        assertTrue(classifier.isBond("TRQFINB26110"));
        assertTrue(classifier.isBond("XS2345678901"));
        assertFalse(classifier.isMoneyMarketOrRepo("TRDTERVK2618", null, "İPOTEK TEMİNATLI TAHVİL"));
        assertTrue(classifier.isBond("TRDTERVK2618", null, "İPOTEK TEMİNATLI TAHVİL"));

        assertEquals("THYAO", classifier.extractUnderlyingTicker("O_THYAOE0926C300", null));
        assertEquals("THYAO", classifier.extractUnderlyingTicker("F_THYAO0826S0", null));
        assertEquals("XU030", classifier.extractUnderlyingTicker("F_XU030", null));

        assertTrue(classifier.isNonTradableForEquityHistory("HMV", AssetClass.FUND, "Hisse Fonu"));
        assertEquals("THYAO", InstrumentClassificationService.normalizeSymbolKey("thyao.is"));
        assertEquals("USDTRY", InstrumentClassificationService.normalizeSymbolKey("USDTRY=X"));
    }

    @Test
    @DisplayName("HoldingConsolidator net LONG VİOP pozisyonunu küçük bir short bacakla birleşince short yapmamalı")
    void shouldKeepNetLongViopAsLongAfterConsolidation() {
        var longLeg = com.fonmap.infrastructure.parser.dto.ParsedHoldingDto.builder()
                .ticker("F_THYAO1026")
                .securityName("THYAO Vadeli")
                .nominalAmount(new java.math.BigDecimal("100"))
                .totalValue(new java.math.BigDecimal("100000"))
                .weightRatio(new java.math.BigDecimal("0.100000"))
                .isShort(false)
                .assetClassHint(AssetClass.VIOP)
                .build();
        var shortLeg = com.fonmap.infrastructure.parser.dto.ParsedHoldingDto.builder()
                .ticker("F_THYAO1026")
                .securityName("THYAO Vadeli")
                .nominalAmount(new java.math.BigDecimal("20"))
                .totalValue(new java.math.BigDecimal("20000"))
                .weightRatio(new java.math.BigDecimal("0.020000"))
                .isShort(true)
                .assetClassHint(AssetClass.VIOP)
                .build();

        var consolidated = com.fonmap.infrastructure.parser.util.HoldingConsolidator.consolidate(java.util.List.of(longLeg, shortLeg));
        assertEquals(1, consolidated.size());
        assertFalse(Boolean.TRUE.equals(consolidated.get(0).getIsShort()));
        assertEquals(0, new java.math.BigDecimal("0.080000").compareTo(consolidated.get(0).getWeightRatio()));
    }
}
