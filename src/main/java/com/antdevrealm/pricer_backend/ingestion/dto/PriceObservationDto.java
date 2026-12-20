package com.antdevrealm.pricer_backend.ingestion.dto;

import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

public record PriceObservationDto(
        UUID retailerProductId,
        UUID outletId,
        LocalDate observedOn,
        Instant fetchedAt,
        UUID ingestionRunId,
        LocalDate sourcePriceDate,
        BigDecimal price,
        BigDecimal regularPrice,
        BigDecimal omnibusPrice,
        BigDecimal sourceUnitPrice,
        BigDecimal sourceUnitQuantity,
        String sourceUnit,
        Boolean onPromotion,
        Boolean hasPromotionPrice,
        Boolean everydayLowPrice,
        Boolean priceReduced,
        LocalDate priceReducedSince,
        String priceReductionReason,
        Boolean multibuyDiscount,
        Boolean percentageDiscount,
        Boolean appVoucher
) {

    public PriceObservationDto {
        Objects.requireNonNull(retailerProductId, "retailerProductId");
        Objects.requireNonNull(outletId, "outletId");
        Objects.requireNonNull(observedOn, "observedOn");
        Objects.requireNonNull(fetchedAt, "fetchedAt");
        Objects.requireNonNull(ingestionRunId, "ingestionRunId");
        requireMoney("price", price);
        requireMoney("regularPrice", regularPrice);
        requireMoney("omnibusPrice", omnibusPrice);
        requireFits("sourceUnitPrice", sourceUnitPrice, 12, 4);
        requireFits("sourceUnitQuantity", sourceUnitQuantity, 10, 3);
        requireStorableText("sourceUnit", sourceUnit);
        requireStorableText("priceReductionReason", priceReductionReason);
    }

    public static PriceObservationDto unavailable(UUID retailerProductId, UUID outletId, LocalDate observedOn,
                                            Instant fetchedAt, UUID ingestionRunId) {
        return new PriceObservationDto(retailerProductId, outletId, observedOn, fetchedAt, ingestionRunId,
                null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    public PriceObservationStatus status() {
        return price == null ? PriceObservationStatus.UNAVAILABLE : PriceObservationStatus.OK;
    }

    private static void requireMoney(String name, BigDecimal value) {
        requireFits(name, value, 10, 2);
        if (value != null && value.signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative: " + value);
        }
    }

    private static void requireStorableText(String name, String value) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " contains U+0000, which Postgres text cannot store");
        }
    }

    // Refuses instead of rounding: Postgres would silently round extra decimals into the column.
    private static void requireFits(String name, BigDecimal value, int precision, int scale) {
        if (value == null) {
            return;
        }
        boolean tooManyDecimals = value.stripTrailingZeros().scale() > scale;
        boolean tooLarge = value.abs().compareTo(BigDecimal.TEN.pow(precision - scale)) >= 0;
        if (tooManyDecimals || tooLarge) {
            throw new IllegalArgumentException(
                    name + " " + value + " does not fit numeric(" + precision + "," + scale + ")");
        }
    }
}
