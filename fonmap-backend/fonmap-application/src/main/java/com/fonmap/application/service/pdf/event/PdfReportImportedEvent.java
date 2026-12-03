package com.fonmap.application.service.pdf.event;

import java.util.UUID;

/**
 * Yeni bir fon portföy raporu veritabanına başarıyla kaydedildiğinde yayınlanan domain olayı.
 */
public record PdfReportImportedEvent(UUID snapshotId, String fundCode) {
}
