package com.antdevrealm.pricer_backend.price.repository;

import com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto;
import com.antdevrealm.pricer_backend.price.entity.PriceObservationEntity;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Reads only: the plain Repository brings no save or delete. Rows are written by the upsert in ingestion. */
public interface PriceObservationRepository extends Repository<PriceObservationEntity, UUID> {

    /**
     * Prices of the given products, newest first, both days included. Only prices from the default outlet of the
     * listing's own retailer.
     * <p>On a day with a multibuy offer ("2 + 2 free") the stored price and unit price only hold for several items. The
     * regular price, which one item costs, is returned instead, without a unit price: scaling the rounded one up can be
     * wrong by a cent. The promotion flag stays as the store sent it.
     */
    @Query("""
            select new com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto(
                rp.id, po.observedOn,
                case when po.multibuyDiscount = true then po.regularPrice else po.price end,
                po.onPromotion,
                case when coalesce(po.multibuyDiscount, false) = false then po.sourceUnitPrice end,
                po.sourceUnitQuantity, po.sourceUnit)
            from PriceObservationEntity po
            join po.retailerProduct rp
            join rp.product p
            join po.outlet o
            where p.slug in :productSlugs
                and o.isDefault = true and o.retailer = rp.retailer and po.observedOn between :firstDay and :lastDay
            order by po.observedOn desc""")
    List<ObservedPriceDto> findAtDefaultOutlets(Collection<String> productSlugs, LocalDate firstDay, LocalDate lastDay);
}
