package com.antdevrealm.pricer_backend.badge.value;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

public record PricePoint(
        LocalDate date,
        BigDecimal price,
        BigDecimal regularPrice,
        Boolean onPromotion,
        LocalDate priceReducedSince) {

    public PricePoint {
        Objects.requireNonNull(date, "date");
        if (price != null && price.signum() <= 0) {
            throw new IllegalArgumentException("price must be > 0, was " + price);
        }
    }

    public boolean isPriced() {
        return price != null;
    }

    public boolean isKnownPromotion() {
        return Boolean.TRUE.equals(onPromotion);
    }
}
