package com.fonmap.infrastructure.client.kap.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * KAP'tan veya yerel örnek klasöründen temin edilen portföy dağılım PDF içeriği ve üst verileri.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = "content")
public class KapPdfDto {

    private String fundCode;

    private String fileName;

    private byte[] content;

    private String sha256Hash;

    private String source;

    private LocalDateTime downloadedAt;

    private LocalDateTime publishDate;

    private java.time.LocalDate disclosurePeriodDate;

    private String disclosureId;

    private String pdfUrl;

    public int getSizeInBytes() {
        return content != null ? content.length : 0;
    }

    public double getSizeInKb() {
        return getSizeInBytes() / 1024.0;
    }

    public boolean isEmpty() {
        return content == null || content.length == 0;
    }
}
