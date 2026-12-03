package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.DailyHoldingDrift;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Günlük kalibre edilmiş portföy ağırlık kayması kayıtlarının veritabanı erişim katmanı.
 */
@Repository
public interface DailyHoldingDriftRepository extends JpaRepository<DailyHoldingDrift, Long> {

    @Query("SELECT d FROM DailyHoldingDrift d JOIN FETCH d.holding h JOIN FETCH h.instrument WHERE d.snapshot.id = :snapshotId AND d.driftDate = :driftDate")
    List<DailyHoldingDrift> findBySnapshotIdAndDriftDateWithHolding(
            @Param("snapshotId") UUID snapshotId,
            @Param("driftDate") LocalDate driftDate
    );

    @Query("SELECT d FROM DailyHoldingDrift d WHERE d.fund.id = :fundId AND d.driftDate = :driftDate")
    List<DailyHoldingDrift> findByFundIdAndDriftDate(
            @Param("fundId") UUID fundId,
            @Param("driftDate") LocalDate driftDate
    );

    boolean existsBySnapshotIdAndDriftDate(UUID snapshotId, LocalDate driftDate);

    boolean existsByFundIdAndDriftDate(UUID fundId, LocalDate driftDate);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("DELETE FROM DailyHoldingDrift d WHERE d.snapshot.id = :snapshotId AND d.driftDate = :driftDate")
    void deleteBySnapshotIdAndDriftDate(
            @Param("snapshotId") UUID snapshotId,
            @Param("driftDate") LocalDate driftDate
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM DailyHoldingDrift d WHERE d.snapshot.id = :snapshotId")
    void deleteBySnapshotId(@Param("snapshotId") UUID snapshotId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM DailyHoldingDrift d WHERE d.fund.id = :fundId")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
