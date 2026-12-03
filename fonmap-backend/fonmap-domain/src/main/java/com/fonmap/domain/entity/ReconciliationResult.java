package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Seans sonu tahmini fon getirisi ile resmi TEFAS getirisi arasındaki gün sonu mutabakat kaydı.
 */
@Entity
@Table(name = "reconciliation_results", uniqueConstraints = {
        @UniqueConstraint(name = "reconciliation_results_fund_id_date_key", columnNames = {"fund_id", "date"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReconciliationResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    private Fund fund;

    @Column(name = "date", nullable = false)
    @NotNull(message = "Mutabakat tarihi boş olamaz")
    private LocalDate date;

    @Column(name = "predicted_return", nullable = false, precision = 8, scale = 6)
    @NotNull(message = "Tahmin edilen getiri boş olamaz")
    private BigDecimal predictedReturn;

    @Column(name = "actual_return", precision = 8, scale = 6)
    private BigDecimal actualReturn;

    // predictedReturn - actualReturn
    @Column(name = "error_diff", precision = 8, scale = 6)
    private BigDecimal errorDiff;

    @Column(name = "absolute_error", precision = 8, scale = 6)
    private BigDecimal absoluteError;

    @Column(name = "is_verified", nullable = false)
    @Builder.Default
    private Boolean isVerified = false;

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
