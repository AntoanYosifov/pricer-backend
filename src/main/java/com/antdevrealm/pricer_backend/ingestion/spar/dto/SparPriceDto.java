package com.antdevrealm.pricer_backend.ingestion.spar.dto;

import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record SparPriceDto(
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

    public SparPriceDto {
        warnings = List.copyOf(warnings);
    }

    public PriceObservationDto toPriceObservationDto(UUID retailerProductId, UUID outletId, LocalDate observedOn,
                                         Instant fetchedAt, UUID ingestionRunId) {
        return new PriceObservationDto(retailerProductId, outletId, observedOn, fetchedAt, ingestionRunId,
                sourcePriceDate, price, regularPrice, omnibusPrice,
                sourceUnitPrice, sourceUnitQuantity, sourceUnit,
                onPromotion, hasPromotionPrice, everydayLowPrice,
                priceReduced, priceReducedSince, priceReductionReason,
                multibuyDiscount, percentageDiscount, appVoucher);
    }
}
