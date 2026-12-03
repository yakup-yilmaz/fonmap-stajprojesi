package com.fonmap.infrastructure.client.kap;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;

@Tag("integration")
@Disabled("Yerel ham PDF inceleme testi - CI ortamında çalıştırılmaz")
public class KapRawDownloadTest {

    @Test
    public void testRawKapDownloadParsing() throws Exception {
        String customPath = System.getProperty("fonmap.inspect.pdf");
        File file = (customPath != null && !customPath.isBlank())
                ? new File(customPath)
                : new File("../../samples/TTE_2026_09.pdf");
        Assumptions.assumeTrue(file.exists(), "İncelenecek yerel PDF bulunamadı: " + file.getPath());

        byte[] rawBytes = Files.readAllBytes(file.toPath());
        System.out.println("Raw bytes length: " + rawBytes.length);

        try {
            PDDocument doc = Loader.loadPDF(rawBytes);
            System.out.println("Raw bytes loaded successfully! Pages: " + doc.getNumberOfPages());
            doc.close();
        } catch (Exception e) {
            System.out.println("Direct load failed: " + e.getMessage());
        }

        // Java serileştirme başlığı (0xAC 0xED) varsa %PDF- imzasından itibaren ayıkla
        byte[] pdfBytes = rawBytes;
        if (rawBytes.length > 4 && rawBytes[0] == (byte) 0xAC && rawBytes[1] == (byte) 0xED) {
            for (int i = 0; i < Math.min(rawBytes.length - 4, 1024); i++) {
                if (rawBytes[i] == '%' && rawBytes[i+1] == 'P' && rawBytes[i+2] == 'D' && rawBytes[i+3] == 'F') {
                    pdfBytes = java.util.Arrays.copyOfRange(rawBytes, i, rawBytes.length);
                    System.out.println("Found %PDF at offset " + i + ", stripped " + i + " bytes");
                    break;
                }
            }
        }

        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            System.out.println("Unwrapped bytes loaded successfully! Pages: " + doc.getNumberOfPages());
        }
    }
}
