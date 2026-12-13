package com.antdevrealm.pricer_backend.ingestion.spar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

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
}
