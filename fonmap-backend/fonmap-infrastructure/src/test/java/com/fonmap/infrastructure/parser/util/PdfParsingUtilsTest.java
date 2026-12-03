package com.fonmap.infrastructure.parser.util;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PdfParsingUtilsTest {

    @Test
    void normalizeTurkishAscii_handlesDottedAndDotlessI() {
        assertEquals("RAPOR TARIHI / DONEMI / AGUSTOS / IS",
                PdfParsingUtils.normalizeTurkishAscii("Rapor Tarihi / Dönemi / Ağustos / İş"));
        assertEquals("", PdfParsingUtils.normalizeTurkishAscii(null));
    }

    @Test
    void rootLocaleUpperCase_preservesAsciiI() {
        assertEquals("TI2", "ti2".toUpperCase(Locale.ROOT));
        assertEquals("ISCTR", "isctr".toUpperCase(Locale.ROOT));
    }
}
