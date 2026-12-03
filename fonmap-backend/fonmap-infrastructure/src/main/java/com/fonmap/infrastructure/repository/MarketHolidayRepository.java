package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.MarketHoliday;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Borsa İstanbul resmi tatil ve yarım gün takviminin veritabanı erişim katmanı.
 */
@Repository
public interface MarketHolidayRepository extends JpaRepository<MarketHoliday, Long> {

    @Query("SELECT CASE WHEN COUNT(h) > 0 THEN true ELSE false END FROM MarketHoliday h WHERE h.holidayDate = :holidayDate")
    boolean existsByHolidayDate(@Param("holidayDate") LocalDate holidayDate);

    @Query("SELECT h FROM MarketHoliday h WHERE h.holidayDate = :holidayDate")
    Optional<MarketHoliday> findByHolidayDate(@Param("holidayDate") LocalDate holidayDate);

    @Query("SELECT CASE WHEN COUNT(h) > 0 THEN true ELSE false END FROM MarketHoliday h " +
           "WHERE h.holidayDate = :holidayDate AND h.isHalfDay = false")
    boolean existsByHolidayDateAndIsHalfDayFalse(@Param("holidayDate") LocalDate holidayDate);
}
