package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.EstimateDetail;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Tahmin çalıştırmalarına ait enstrüman bazlı katkı satırlarının veritabanı erişim katmanı.
 */
@Repository
public interface EstimateDetailRepository extends JpaRepository<EstimateDetail, Long> {

    @Query("SELECT ed FROM EstimateDetail ed JOIN FETCH ed.instrument WHERE ed.estimateRun.id = :estimateRunId ORDER BY ed.weightedContribution DESC")
    List<EstimateDetail> findByEstimateRunIdWithInstrument(@Param("estimateRunId") UUID estimateRunId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM EstimateDetail ed WHERE ed.estimateRun.id IN (SELECT er.id FROM EstimateRun er WHERE er.snapshot.id = :snapshotId)")
    void deleteBySnapshotId(@Param("snapshotId") UUID snapshotId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM EstimateDetail ed WHERE ed.estimateRun.id IN (SELECT er.id FROM EstimateRun er WHERE er.fund.id = :fundId)")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
