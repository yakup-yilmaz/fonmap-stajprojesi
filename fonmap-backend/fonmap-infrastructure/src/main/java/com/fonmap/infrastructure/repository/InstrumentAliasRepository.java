package com.fonmap.infrastructure.repository;

import com.fonmap.domain.entity.InstrumentAlias;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * PDF varlık isimlerini kanonik enstrümanlara bağlayan alias kayıtlarının veritabanı erişim katmanı.
 */
@Repository
public interface InstrumentAliasRepository extends JpaRepository<InstrumentAlias, Long> {

    @Query("SELECT ia FROM InstrumentAlias ia LEFT JOIN FETCH ia.instrument WHERE ia.rawName = :rawName")
    Optional<InstrumentAlias> findByRawNameWithInstrument(@Param("rawName") String rawName);

    @Query("SELECT ia FROM InstrumentAlias ia LEFT JOIN FETCH ia.instrument WHERE ia.isApproved = false ORDER BY ia.createdAt DESC")
    List<InstrumentAlias> findAllUnapprovedWithInstrument();
}
