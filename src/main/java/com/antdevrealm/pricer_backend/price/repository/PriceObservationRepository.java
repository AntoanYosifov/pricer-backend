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

    /** Newest first, both days included. Only prices from the default outlet of the listing's own retailer. */
    @Query("""
            select new com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto(
                rp.id, po.observedOn, po.price, po.onPromotion)
            from PriceObservationEntity po
            join po.retailerProduct rp
            join po.outlet o
            where o.isDefault = true and o.retailer = rp.retailer and po.observedOn between :firstDay and :lastDay
            order by po.observedOn desc""")
    List<ObservedPriceDto> findAtDefaultOutlets(LocalDate firstDay, LocalDate lastDay);

    /** The same prices as {@link #findAtDefaultOutlets}, of one product only. */
    @Query("""
            select new com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto(
                rp.id, po.observedOn, po.price, po.onPromotion)
            from PriceObservationEntity po
            join po.retailerProduct rp
            join rp.product p
            join po.outlet o
            where p.slug = :productSlug
                and o.isDefault = true and o.retailer = rp.retailer and po.observedOn between :firstDay and :lastDay
            order by po.observedOn desc""")
    List<ObservedPriceDto> findAtDefaultOutletsByProduct(String productSlug, LocalDate firstDay, LocalDate lastDay);
}
