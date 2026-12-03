package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Bir fonun belirli rapor tarihindeki ayrıştırılmış portföy özeti ve toplam net varlık değeri kaydı.
 */
@Entity
@Table(name = "fund_snapshots")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FundSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    private Fund fund;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "report_id", nullable = false, unique = true)
    private FundReport report;

    @Column(name = "snapshot_date", nullable = false)
    @NotNull(message = "Snapshot tarihi boş olamaz")
    private LocalDate snapshotDate;

    @Column(name = "total_net_asset_value", nullable = false, precision = 18, scale = 2)
    @NotNull(message = "TNV boş olamaz")
    private BigDecimal totalNetAssetValue;

    @Column(name = "stock_ratio", nullable = false, precision = 6, scale = 4)
    @NotNull(message = "Hisse oranı boş olamaz")
    private BigDecimal stockRatio;

    @Column(name = "viop_cash_ratio", nullable = false, precision = 6, scale = 4)
    @NotNull(message = "VİOP teminat oranı boş olamaz")
    private BigDecimal viopCashRatio;

    @Column(name = "is_suspicious", nullable = false)
    @Builder.Default
    private Boolean isSuspicious = false;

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
