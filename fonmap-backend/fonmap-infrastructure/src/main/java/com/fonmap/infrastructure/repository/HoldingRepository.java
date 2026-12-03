package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.Holding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Portföy snapshot'larına ait hisse ve türev pozisyon satırlarının veritabanı erişim katmanı.
 */
@Repository
public interface HoldingRepository extends JpaRepository<Holding, UUID> {

    @Query("SELECT h FROM Holding h JOIN FETCH h.instrument WHERE h.snapshot.id = :snapshotId ORDER BY h.weightRatio DESC")
    List<Holding> findBySnapshotIdWithInstrument(@Param("snapshotId") UUID snapshotId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Holding h WHERE h.snapshot.id = :snapshotId")
    void deleteBySnapshotId(@Param("snapshotId") UUID snapshotId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Holding h WHERE h.snapshot.id IN (SELECT s.id FROM FundSnapshot s WHERE s.fund.id = :fundId)")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
