package com.fonmap.domain.entity;

import com.fonmap.domain.enums.ReportStatus;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * KAP'tan indirilen aylık portföy dağılım raporu PDF'lerinin arşiv, SHA-256 ve işleme durumu kaydı.
 */
@Entity
@Table(name = "fund_reports", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"fund_id", "report_date"}),
        @UniqueConstraint(columnNames = {"fund_id", "pdf_sha256"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FundReport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    private Fund fund;

    @Column(name = "report_date", nullable = false)
    @NotNull(message = "Rapor tarihi boş olamaz")
    private LocalDate reportDate;

    @Column(name = "publish_date", nullable = false)
    private LocalDateTime publishDate;

    @Column(name = "pdf_url", nullable = false, length = 500)
    private String pdfUrl;

    @Column(name = "pdf_sha256", nullable = false, length = 64)
    private String pdfSha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    @NotNull(message = "Rapor durumu boş olamaz")
    @Builder.Default
    private ReportStatus status = ReportStatus.DOWNLOADED;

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
