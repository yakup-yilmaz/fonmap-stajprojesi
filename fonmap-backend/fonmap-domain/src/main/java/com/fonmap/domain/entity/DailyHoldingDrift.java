package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Seans açılışında önceki kapanış fiyatlarına göre kalibre edilip gün boyunca sabitlenen varlık ağırlık kayması kaydı.
 */
@Entity
@Table(name = "daily_holding_drifts", uniqueConstraints = {
        @UniqueConstraint(name = "uk_holding_drift_date", columnNames = {"holding_id", "drift_date"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DailyHoldingDrift {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false, nullable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    @NotNull(message = "Fon referansı boş olamaz")
    private Fund fund;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "snapshot_id", nullable = false)
    @NotNull(message = "Snapshot referansı boş olamaz")
    private FundSnapshot snapshot;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "holding_id", nullable = false)
    @NotNull(message = "Holding referansı boş olamaz")
    private Holding holding;

    @Column(name = "drift_date", nullable = false)
    @NotNull(message = "Drift tarihi boş olamaz")
    private LocalDate driftDate;

    @Column(name = "initial_weight", nullable = false, precision = 8, scale = 6)
    @NotNull(message = "Başlangıç ağırlığı boş olamaz")
    private BigDecimal initialWeight;

    // G_i = P_i(t-1) / P_i(t_0)
    @Column(name = "growth_factor", nullable = false, precision = 10, scale = 6)
    @NotNull(message = "Büyüme katsayısı boş olamaz")
    private BigDecimal growthFactor;

    @Column(name = "effective_weight", nullable = false, precision = 8, scale = 6)
    @NotNull(message = "Efektif ağırlık boş olamaz")
    private BigDecimal effectiveWeight;

    @Column(name = "previous_close", precision = 18, scale = 6)
    private BigDecimal previousClose;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}
