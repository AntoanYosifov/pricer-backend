package com.antdevrealm.pricer_backend.price.repository;

import com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto;
import com.antdevrealm.pricer_backend.price.entity.PriceObservationEntity;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Reads only: the plain Repository brings no save or delete. Rows are written by the upsert in ingestion. */
public interface PriceObservationRepository extends Repository<PriceObservationEntity, UUID> {

    /** Both days are included. Prices of other outlets than the retailer's default are left out. */
    @Query("""
            select new com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto(
                po.retailerProduct.id, po.observedOn, po.price, po.regularPrice, po.onPromotion, po.priceReducedSince)
            from PriceObservationEntity po
            join po.outlet o
            where o.isDefault = true and po.observedOn between :firstDay and :lastDay
            order by po.observedOn desc""")
    List<ObservedPriceDto> findAtDefaultOutlets(LocalDate firstDay, LocalDate lastDay);
}
