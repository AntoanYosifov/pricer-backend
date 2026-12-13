package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.observation.ObservedPrice;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record SparPrice(
        String articleId,
        BigDecimal price,
        BigDecimal regularPrice,
        BigDecimal omnibusPrice,
        BigDecimal sourceUnitPrice,
        BigDecimal sourceUnitQuantity,
        String sourceUnit,
        LocalDate sourcePriceDate,
        Boolean onPromotion,
        Boolean hasPromotionPrice,
        Boolean everydayLowPrice,
        Boolean priceReduced,
        LocalDate priceReducedSince,
        String priceReductionReason,
        Boolean multibuyDiscount,
        Boolean percentageDiscount,
        Boolean appVoucher,
        List<String> warnings
) {

    public SparPrice {
        warnings = List.copyOf(warnings);
    }

    public ObservedPrice toObservedPrice(UUID retailerProductId, UUID outletId, LocalDate observedOn,
                                         Instant fetchedAt, UUID ingestionRunId) {
        return new ObservedPrice(retailerProductId, outletId, observedOn, fetchedAt, ingestionRunId,
                sourcePriceDate, price, regularPrice, omnibusPrice,
                sourceUnitPrice, sourceUnitQuantity, sourceUnit,
                onPromotion, hasPromotionPrice, everydayLowPrice,
                priceReduced, priceReducedSince, priceReductionReason,
                multibuyDiscount, percentageDiscount, appVoucher);
    }
}
