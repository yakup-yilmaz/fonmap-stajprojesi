package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Enstrümanların anlık piyasa fiyatı, önceki kapanış ve günlük getiri oranlarının zaman serisi kaydı.
 */
@Entity
@Table(name = "price_quotes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PriceQuote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "instrument_id", nullable = false)
    private Instrument instrument;

    @Column(name = "current_price", nullable = false, precision = 18, scale = 6)
    @NotNull(message = "Anlık fiyat boş olamaz")
    private BigDecimal currentPrice;

    @Column(name = "previous_close", nullable = false, precision = 18, scale = 6)
    @NotNull(message = "Dünkü kapanış fiyatı boş olamaz")
    private BigDecimal previousClose;

    // (current_price / previous_close) - 1
    @Column(name = "daily_change_ratio", nullable = false, precision = 8, scale = 6)
    @NotNull(message = "Günlük değişim oranı boş olamaz")
    private BigDecimal dailyChangeRatio;

    @Column(name = "quote_time", nullable = false)
    @NotNull(message = "Fiyat zamanı boş olamaz")
    private LocalDateTime quoteTime;

    @Column(name = "source", nullable = false, length = 50)
    @NotBlank(message = "Fiyat kaynağı boş olamaz")
    private String source;
}
