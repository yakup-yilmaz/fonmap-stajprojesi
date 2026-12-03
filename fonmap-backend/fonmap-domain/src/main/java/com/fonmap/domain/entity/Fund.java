package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Sistemde takip edilen yatırım fonunun temel kimlik, yönetici ve gider oranı kaydı.
 */
@Entity
@Table(name = "funds")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Fund {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", nullable = false, unique = true, length = 10)
    @NotBlank(message = "Fon kodu boş olamaz")
    @Size(max = 10, message = "Fon kodu en fazla 10 karakter olabilir")
    private String code;

    @Column(name = "title", nullable = false)
    @NotBlank(message = "Fon adı boş olamaz")
    private String title;

    @Column(name = "manager", nullable = false)
    @NotBlank(message = "Yönetici şirket adı boş olamaz")
    private String manager;

    // Ondalık oran (ör. 0.0200 = yıllık %2.00); günlük gider payı için 252 iş gününe bölünür.
    @Column(name = "annual_fee_ratio", nullable = false, precision = 6, scale = 4)
    @NotNull(message = "Yıllık gider oranı boş olamaz")
    private BigDecimal annualFeeRatio;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Column(name = "deleted_by", length = 100)
    private String deletedBy;

    public boolean isDeleted() {
        return this.deletedAt != null;
    }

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
