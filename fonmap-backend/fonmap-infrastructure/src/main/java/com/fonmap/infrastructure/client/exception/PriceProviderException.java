package com.fonmap.infrastructure.client.exception;

/**
 * Dış fiyat sağlayıcılarında ağ veya API hatası oluştuğunda fırlatılan çalışma zamanı istisnası.
 */
public class PriceProviderException extends RuntimeException {

    private final String providerName;
    private final String symbol;

    public PriceProviderException(String providerName, String symbol, String message) {
        super(String.format("[%s] '%s' için fiyat çekilemedi: %s", providerName, symbol, message));
        this.providerName = providerName;
        this.symbol = symbol;
    }

    public PriceProviderException(String providerName, String symbol, String message, Throwable cause) {
        super(String.format("[%s] '%s' için fiyat çekilemedi: %s", providerName, symbol, message), cause);
        this.providerName = providerName;
        this.symbol = symbol;
    }

    public String getProviderName() {
        return providerName;
    }

    public String getSymbol() {
        return symbol;
    }
}
