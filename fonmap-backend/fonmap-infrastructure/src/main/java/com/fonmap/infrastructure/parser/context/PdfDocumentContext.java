package com.fonmap.infrastructure.parser.context;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDate;
import java.util.List;

/**
 * Format tanıma, tarih çıkarımı ve tablo ayrıştırıcılar arasında paylaşılan tek geçişli PDF metin ve yönelim bağlamı.
 */
@Getter
@Builder
public class PdfDocumentContext {

    private final byte[] pdfBytes;
    private final int totalPages;
    private final int extractedPages;
    private final boolean landscape;
    private final List<String> rawLines;
    private final List<String> normalizedLines;
    private final NumberLocale numberLocale;
    private final LocalDate kapPublishDate;
    private final LocalDate printDate;
    private final String sniffSample;
}
