package com.fonmap.infrastructure.parser.strategy;

import com.fonmap.infrastructure.parser.context.PdfDocumentContext;
import com.fonmap.infrastructure.parser.dto.ParsedPortfolioReportDto;

/**
 * KAP portföy dağılım raporu PDF'lerini farklı şablonlara göre ayrıştıran strateji arayüzü.
 */
public interface PdfParserStrategy {

    boolean supports(String fundCode, String managerName);

    ParsedPortfolioReportDto parse(byte[] pdfContent, String fundCode) throws Exception;

    default ParsedPortfolioReportDto parseDocument(PdfDocumentContext context, String fundCode) throws Exception {
        return parse(context.getPdfBytes(), fundCode);
    }

    default int sniffScore(byte[] pdfContent, String textSample, boolean isLandscape) {
        return 0;
    }

    default int sniffDocumentScore(PdfDocumentContext context) {
        return sniffScore(context.getPdfBytes(), context.getSniffSample(), context.isLandscape());
    }

    String getStrategyName();
}
