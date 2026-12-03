package com.fonmap.domain.entity;

import com.fonmap.domain.enums.ConfidenceLevel;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Fon için gün içi üretilen tahmini net getiri ve kapsama oranı çalıştırma kaydı.
 */
@Entity
@Table(name = "estimate_runs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EstimateRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    private Fund fund;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "snapshot_id", nullable = false)
    private FundSnapshot snapshot;

    @Column(name = "estimated_return", nullable = false, precision = 8, scale = 6)
    @NotNull(message = "Tahmini getiri boş olamaz")
    private BigDecimal estimatedReturn;

    @Column(name = "coverage_ratio", nullable = false, precision = 6, scale = 4)
    @NotNull(message = "Kapsama oranı boş olamaz")
    private BigDecimal coverageRatio;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidence_level", nullable = false, length = 20)
    @NotNull(message = "Güven seviyesi boş olamaz")
    private ConfidenceLevel confidenceLevel;

    @Column(name = "calculated_at", nullable = false)
    @NotNull(message = "Hesaplama zamanı boş olamaz")
    private LocalDateTime calculatedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
        if (this.calculatedAt == null) {
            this.calculatedAt = LocalDateTime.now();
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
