package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.enums.AssetClass;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Kanonik finansal enstrüman kataloğunun veritabanı erişim katmanı.
 */
@Repository
public interface InstrumentRepository extends JpaRepository<Instrument, Long> {

    @Query("SELECT i FROM Instrument i WHERE i.ticker = :ticker")
    Optional<Instrument> findByTicker(@Param("ticker") String ticker);

    @Query("SELECT i FROM Instrument i WHERE i.isinCode = :isinCode")
    Optional<Instrument> findByIsinCode(@Param("isinCode") String isinCode);

    @Query("SELECT i FROM Instrument i WHERE i.assetClass = :assetClass ORDER BY i.ticker ASC")
    List<Instrument> findByAssetClass(@Param("assetClass") AssetClass assetClass);
}
