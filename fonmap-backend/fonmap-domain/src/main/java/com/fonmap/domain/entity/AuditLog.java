package com.fonmap.domain.entity;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Sistemdeki kritik yönetim işlemlerinin değişmez (append-only) denetim izi kaydı.
 */
@Entity
@Table(name = "audit_logs")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "user_id", nullable = false)
    @NotNull(message = "Kullanıcı ID boş olamaz")
    private UUID userId;

    @Column(name = "action", nullable = false, length = 100)
    @NotBlank(message = "İşlem tipi boş olamaz")
    private String action;

    @Column(name = "entity_name", nullable = false, length = 100)
    @NotBlank(message = "Entity adı boş olamaz")
    private String entityName;

    @Column(name = "entity_id", nullable = false, length = 100)
    @NotBlank(message = "Entity ID boş olamaz")
    private String entityId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "old_values", columnDefinition = "jsonb")
    private String oldValues;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "new_values", columnDefinition = "jsonb")
    private String newValues;

    @Column(name = "ip_address", nullable = false, length = 45)
    private String ipAddress;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = LocalDateTime.now();
        }
    }
}
