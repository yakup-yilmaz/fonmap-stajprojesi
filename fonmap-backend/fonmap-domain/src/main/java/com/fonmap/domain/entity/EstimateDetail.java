package com.fonmap.domain.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/**
 * Bir fon getiri tahminini oluşturan enstrüman bazlı ağırlıklı katkı satırı.
 */
@Entity
@Table(name = "estimate_details")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EstimateDetail {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "estimate_run_id", nullable = false)
    private EstimateRun estimateRun;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "instrument_id", nullable = false)
    private Instrument instrument;

    @Column(name = "effective_weight", nullable = false, precision = 8, scale = 6)
    private BigDecimal effectiveWeight;

    @Column(name = "is_short", nullable = false)
    @Builder.Default
    private Boolean isShort = false;

    @Column(name = "asset_return", nullable = false, precision = 8, scale = 6)
    private BigDecimal assetReturn;

    @Column(name = "weighted_contribution", nullable = false, precision = 8, scale = 6)
    private BigDecimal weightedContribution;
}
