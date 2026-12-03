package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.EstimateRun;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Fon bazında üretilen gün içi tahmini getiri çalıştırmalarının veritabanı erişim katmanı.
 */
@Repository
public interface EstimateRunRepository extends JpaRepository<EstimateRun, UUID> {

    @Query("SELECT er FROM EstimateRun er JOIN FETCH er.fund LEFT JOIN FETCH er.snapshot WHERE er.fund.id = :fundId AND er.fund.deletedAt IS NULL ORDER BY er.calculatedAt DESC, er.createdAt DESC")
    List<EstimateRun> findLatestByFundId(@Param("fundId") UUID fundId, Pageable pageable);

    @Query("SELECT er FROM EstimateRun er JOIN FETCH er.fund LEFT JOIN FETCH er.snapshot WHERE er.fund.code = :fundCode AND er.fund.deletedAt IS NULL ORDER BY er.calculatedAt DESC, er.createdAt DESC")
    List<EstimateRun> findLatestByFundCode(@Param("fundCode") String fundCode, Pageable pageable);

    @Query("SELECT er FROM EstimateRun er WHERE er.fund.id = :fundId " +
           "AND er.calculatedAt BETWEEN :startTime AND :endTime ORDER BY er.calculatedAt ASC")
    List<EstimateRun> findEstimateHistory(
            @Param("fundId") UUID fundId,
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime
    );

    @Query("SELECT er FROM EstimateRun er JOIN FETCH er.fund LEFT JOIN FETCH er.snapshot " +
           "WHERE er.fund.deletedAt IS NULL AND er.fund.isActive = true " +
           "AND er.calculatedAt = (SELECT MAX(er2.calculatedAt) FROM EstimateRun er2 WHERE er2.fund.id = er.fund.id) " +
           "ORDER BY er.calculatedAt DESC, er.createdAt DESC")
    List<EstimateRun> findLatestEstimateRunsForActiveFunds();

    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("DELETE FROM EstimateRun er WHERE er.snapshot.id = :snapshotId")
    void deleteBySnapshotId(@Param("snapshotId") UUID snapshotId);

    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM EstimateRun er WHERE er.fund.id = :fundId")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
