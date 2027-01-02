package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** The invented price per kg, l or piece, in the form SPAR sends it. All fields are null for a product without one. */
record DevUnitPrice(BigDecimal price, BigDecimal quantity, String unit) {

    /** Sold by weight: like SPAR, the history has no unit price for it. */
    static final String WITHOUT_UNIT_PRICE = "bananen";

    private static final int SCALE = 4;
    private static final BigDecimal EGGS_IN_A_PACK = BigDecimal.TEN;

    static DevUnitPrice of(String slug, UnitType unitType, BigDecimal price) {
        if (slug.equals(WITHOUT_UNIT_PRICE)) {
            return new DevUnitPrice(null, null, null);
        }
        return switch (unitType) {
            case WEIGHT -> per("kg", price, kilogramsOrLitres(slug));
            case VOLUME -> per("l", price, kilogramsOrLitres(slug));
            case PIECE -> per("Stk.", price, EGGS_IN_A_PACK);
        };
    }

    private static DevUnitPrice per(String unit, BigDecimal price, BigDecimal packSize) {
        return new DevUnitPrice(price.divide(packSize, SCALE, RoundingMode.HALF_UP), BigDecimal.ONE, unit);
    }

    private static BigDecimal kilogramsOrLitres(String slug) {
        return switch (Math.floorMod(slug.hashCode(), 3)) {
            case 0 -> new BigDecimal("0.25");
            case 1 -> new BigDecimal("0.5");
            default -> BigDecimal.ONE;
        };
    }
}
