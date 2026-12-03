package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.FundReport;
import com.fonmap.domain.enums.ReportStatus;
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
 * KAP'tan indirilen aylık portföy dağılım PDF raporlarının veritabanı erişim katmanı.
 */
@Repository
public interface FundReportRepository extends JpaRepository<FundReport, UUID> {

    @Query("SELECT r FROM FundReport r LEFT JOIN FETCH r.fund WHERE r.pdfSha256 = :pdfSha256")
    Optional<FundReport> findByPdfSha256(@Param("pdfSha256") String pdfSha256);

    @Query("SELECT r FROM FundReport r JOIN FETCH r.fund WHERE r.pdfSha256 = :pdfSha256 AND r.fund.deletedAt IS NULL")
    List<FundReport> findActiveByPdfSha256(@Param("pdfSha256") String pdfSha256);

    @Query("SELECT r FROM FundReport r JOIN FETCH r.fund WHERE r.fund.id = :fundId AND r.pdfSha256 = :pdfSha256")
    Optional<FundReport> findByFundIdAndPdfSha256(
            @Param("fundId") UUID fundId,
            @Param("pdfSha256") String pdfSha256
    );

    @Query("SELECT CASE WHEN COUNT(r) > 0 THEN true ELSE false END FROM FundReport r " +
           "WHERE r.fund.id = :fundId AND r.status = :status AND r.reportDate BETWEEN :startDate AND :endDate")
    boolean existsByFundIdAndStatusAndReportDateBetween(
            @Param("fundId") UUID fundId,
            @Param("status") ReportStatus status,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate
    );

    @Query("SELECT r FROM FundReport r JOIN FETCH r.fund WHERE r.fund.id = :fundId AND r.reportDate = :reportDate")
    Optional<FundReport> findByFundIdAndReportDateWithFund(
            @Param("fundId") UUID fundId,
            @Param("reportDate") LocalDate reportDate
    );

    @Query("SELECT r FROM FundReport r WHERE r.fund.id = :fundId ORDER BY r.reportDate DESC")
    List<FundReport> findByFundIdOrderByReportDateDesc(@Param("fundId") UUID fundId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM FundReport r WHERE r.fund.id = :fundId")
    void deleteByFundId(@Param("fundId") UUID fundId);
}
