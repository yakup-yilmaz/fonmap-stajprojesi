package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.FundSnapshot;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Fonun ayda 1 kez yayımlanan portföy dağılım özetlerini yönetir.
 */
@Repository
public interface FundSnapshotRepository extends JpaRepository<FundSnapshot, UUID> {

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report WHERE fs.id = :id AND fs.fund.deletedAt IS NULL")
    Optional<FundSnapshot> findByIdWithFund(@Param("id") UUID id);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report WHERE fs.fund.id = :fundId AND fs.fund.deletedAt IS NULL ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findLatestByFundId(@Param("fundId") UUID fundId, Pageable pageable);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report WHERE fs.fund.code = :fundCode AND fs.fund.deletedAt IS NULL ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findLatestByFundCode(@Param("fundCode") String fundCode, Pageable pageable);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report WHERE fs.fund.code = :fundCode ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findLatestByFundCodeIncludingDeleted(@Param("fundCode") String fundCode, Pageable pageable);

    @Query("SELECT fs FROM FundSnapshot fs WHERE fs.report.id = :reportId")
    Optional<FundSnapshot> findByReportId(@Param("reportId") UUID reportId);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report WHERE fs.fund.code = :fundCode AND fs.fund.deletedAt IS NULL ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findAllByFundCodeOrderByDateDesc(@Param("fundCode") String fundCode);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund WHERE fs.fund.code = :fundCode AND fs.fund.deletedAt IS NULL AND fs.snapshotDate <= :targetDate ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findLatestByFundCodeAndDateBeforeOrEqual(
            @Param("fundCode") String fundCode,
            @Param("targetDate") java.time.LocalDate targetDate,
            Pageable pageable);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund WHERE fs.fund.code = :fundCode AND fs.fund.deletedAt IS NULL AND fs.snapshotDate < :targetDate ORDER BY fs.snapshotDate DESC")
    List<FundSnapshot> findLatestByFundCodeAndDateBefore(
            @Param("fundCode") String fundCode,
            @Param("targetDate") java.time.LocalDate targetDate,
            Pageable pageable);

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report " +
           "WHERE fs.fund.deletedAt IS NULL AND fs.fund.isActive = true " +
           "AND fs.snapshotDate = (SELECT MAX(fs2.snapshotDate) FROM FundSnapshot fs2 WHERE fs2.fund.id = fs.fund.id)")
    List<FundSnapshot> findLatestSnapshotsForAllActiveFunds();

    @Query("SELECT fs FROM FundSnapshot fs JOIN FETCH fs.fund LEFT JOIN FETCH fs.report " +
           "WHERE fs.snapshotDate = (SELECT MAX(fs2.snapshotDate) FROM FundSnapshot fs2 WHERE fs2.fund.id = fs.fund.id)")
    List<FundSnapshot> findLatestSnapshotsForAllFundsIncludingDeleted();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM FundSnapshot fs WHERE fs.fund.id = :fundId")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
