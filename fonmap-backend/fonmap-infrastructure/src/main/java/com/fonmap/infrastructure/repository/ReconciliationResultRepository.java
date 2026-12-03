package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.ReconciliationResult;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Tahmin ve resmi TEFAS getirisi arasındaki gün sonu mutabakat kayıtlarının veritabanı erişim katmanı.
 */
@Repository
public interface ReconciliationResultRepository extends JpaRepository<ReconciliationResult, Long> {

    @Query("SELECT r FROM ReconciliationResult r JOIN FETCH r.fund WHERE r.fund.id = :fundId AND r.date = :date")
    Optional<ReconciliationResult> findByFundIdAndDateWithFund(
            @Param("fundId") UUID fundId,
            @Param("date") LocalDate date
    );

    @Query("SELECT r FROM ReconciliationResult r WHERE r.fund.id = :fundId ORDER BY r.date DESC")
    List<ReconciliationResult> findByFundIdOrderByDateDesc(@Param("fundId") UUID fundId);

    @Query("SELECT MAX(r.date) FROM ReconciliationResult r WHERE r.fund.id = :fundId AND r.isVerified = true")
    Optional<LocalDate> findLatestVerifiedDateByFundId(@Param("fundId") UUID fundId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM ReconciliationResult rr WHERE rr.fund.id = :fundId")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
