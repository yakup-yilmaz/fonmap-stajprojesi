package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.Fund;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;


/**
 * Yatırım fonu ana kayıtlarının (soft-delete destekli) veritabanı erişim katmanı.
 */
@Repository
public interface FundRepository extends JpaRepository<Fund, UUID> {

    @Query("SELECT f FROM Fund f WHERE f.code = :code AND f.deletedAt IS NULL")
    Optional<Fund> findByCode(@Param("code") String code);

    @Query("SELECT f FROM Fund f WHERE f.code = :code AND f.isActive = true AND f.deletedAt IS NULL")
    Optional<Fund> findActiveByCode(@Param("code") String code);

    @Query("SELECT f FROM Fund f WHERE f.isActive = true AND f.deletedAt IS NULL ORDER BY f.displayOrder ASC")
    List<Fund> findAllActiveFundsOrdered();

    @Query("SELECT CASE WHEN COUNT(f) > 0 THEN true ELSE false END FROM Fund f WHERE f.code = :code AND f.deletedAt IS NULL")
    boolean existsByCode(@Param("code") String code);

    @Query("SELECT f FROM Fund f WHERE f.code = :code")
    Optional<Fund> findByCodeIncludingDeleted(@Param("code") String code);

    @Query("SELECT f FROM Fund f WHERE f.deletedAt IS NOT NULL ORDER BY f.deletedAt DESC")
    List<Fund> findAllSoftDeletedOrdered();

    @Query("SELECT f FROM Fund f ORDER BY CASE WHEN f.deletedAt IS NULL THEN 0 ELSE 1 END ASC, f.displayOrder ASC, f.deletedAt DESC")
    List<Fund> findAllOrderedIncludingDeleted();
}
