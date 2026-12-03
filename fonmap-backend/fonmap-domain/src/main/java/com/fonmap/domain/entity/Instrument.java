package com.fonmap.domain.entity;

import com.fonmap.domain.enums.AssetClass;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * Piyasalarda işlem gören finansal enstrümanların kanonik kataloğu (ticker, ISIN, varlık sınıfı).
 */
@Entity
@Table(name = "instruments")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Instrument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "ticker", nullable = false, unique = true, length = 20)
    @NotBlank(message = "Ticker kodu boş olamaz")
    private String ticker;

    @Column(name = "isin_code", unique = true, length = 12)
    private String isinCode;

    @Column(name = "title", nullable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(name = "asset_class", nullable = false, length = 50)
    @NotNull(message = "Varlık sınıfı boş olamaz")
    private AssetClass assetClass;

    @Column(name = "currency", nullable = false, length = 3)
    @NotBlank(message = "Para birimi boş olamaz")
    @Builder.Default
    private String currency = "TRY";

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
