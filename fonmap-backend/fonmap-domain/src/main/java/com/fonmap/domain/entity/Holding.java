package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Bir portföy snapshot'ındaki tekil varlık pozisyonu, tutarı ve fon ağırlık oranı.
 */
@Entity
@Table(name = "holdings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Holding {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "snapshot_id", nullable = false)
    private FundSnapshot snapshot;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "instrument_id", nullable = false)
    private Instrument instrument;

    @Column(name = "nominal_amount", precision = 18, scale = 4)
    private BigDecimal nominalAmount;

    @Column(name = "unit_cost", precision = 18, scale = 6)
    private BigDecimal unitCost;

    @Column(name = "report_price", precision = 18, scale = 6)
    private BigDecimal reportPrice;

    @Column(name = "total_value", nullable = false, precision = 18, scale = 2)
    @NotNull(message = "Toplam değer boş olamaz")
    private BigDecimal totalValue;

    // Ondalık ağırlık (ör. 0.4000 = %40); VİOP'ta kaldıraçlı toplam büyüklük oranını yansıtır.
    @Column(name = "weight_ratio", nullable = false, precision = 6, scale = 4)
    @NotNull(message = "Ağırlık oranı boş olamaz")
    private BigDecimal weightRatio;

    @Column(name = "is_short", nullable = false)
    @Builder.Default
    private Boolean isShort = false;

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
