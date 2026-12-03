package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.PriceQuote;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Enstrüman anlık fiyat zaman serisi kayıtlarının veritabanı erişim katmanı.
 */
@Repository
public interface PriceQuoteRepository extends JpaRepository<PriceQuote, Long> {

    Optional<PriceQuote> findTopByInstrumentIdOrderByQuoteTimeDesc(Long instrumentId);

    @Query("SELECT pq FROM PriceQuote pq JOIN FETCH pq.instrument WHERE pq.instrument.ticker = :ticker ORDER BY pq.quoteTime DESC")
    List<PriceQuote> findLatestByTickerWithInstrument(@Param("ticker") String ticker, Pageable pageable);

    @Query("SELECT pq FROM PriceQuote pq WHERE pq.instrument.id = :instrumentId " +
           "AND pq.quoteTime BETWEEN :startTime AND :endTime ORDER BY pq.quoteTime ASC")
    List<PriceQuote> findPriceHistory(
            @Param("instrumentId") Long instrumentId,
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime
    );
}
