package com.fonmap.infrastructure.client.kap;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;

@Tag("integration")
@Disabled("Yerel inceleme testi - CI ortamında çalıştırılmaz")
public class KapInspectLiveReportTest {

    @Test
    public void testInspectLiveContent() throws Exception {
        String customPath = System.getProperty("fonmap.inspect.pdf");
        File file = (customPath != null && !customPath.isBlank())
                ? new File(customPath)
                : new File("../../samples/TTE_2026_09.pdf");
        Assumptions.assumeTrue(file.exists(), "İncelenecek yerel PDF bulunamadı: " + file.getPath());
        byte[] bytes = Files.readAllBytes(file.toPath());
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            String text = stripper.getText(doc);
            System.out.println("=== LIVE KAP REPORT TEXT (FIRST 800 CHARS) ===");
            System.out.println(text.substring(0, Math.min(800, text.length())));
        }
    }
}
