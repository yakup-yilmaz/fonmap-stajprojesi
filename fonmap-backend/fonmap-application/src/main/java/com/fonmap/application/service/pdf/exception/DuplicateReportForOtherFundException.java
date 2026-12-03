package com.fonmap.application.service.pdf.exception;

/**
 * Aynı SHA-256 parmak izine sahip PDF dosyasının sistemde başka bir fon için kayıtlı olması durumunda fırlatılır.
 */
public class DuplicateReportForOtherFundException extends RuntimeException {

    private final String existingFundCode;

    public DuplicateReportForOtherFundException(String existingFundCode, String message) {
        super(message);
        this.existingFundCode = existingFundCode;
    }

    public String getExistingFundCode() {
        return existingFundCode;
    }
}
