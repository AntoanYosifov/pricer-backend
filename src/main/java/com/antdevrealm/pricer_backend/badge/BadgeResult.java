package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;

import java.math.BigDecimal;
import java.time.LocalDate;

/** @param daysObserved the days {@code usualPrice} is built from, so without the current promotion */
public record BadgeResult(
        BadgeType badgeType,
        BigDecimal currentPrice,
        LocalDate pricedOn,
        BigDecimal usualPrice,
        BigDecimal percentBelowUsual,
        int daysObserved,
        BigDecimal advertisedDiscountPercent,
        BigDecimal promotionDaysPercent,
        LocalDate priceReducedSince) {

    static BadgeResult noCurrentPrice() {
        return new BadgeResult(BadgeType.NO_CURRENT_PRICE, null, null, null, null, 0, null, null, null);
    }

    static BadgeResult stillLearning(PricePoint currentPricePoint, int daysObserved,
                                     BigDecimal advertisedDiscountPercent, BigDecimal promotionDaysPercent) {
        return new BadgeResult(BadgeType.STILL_LEARNING, currentPricePoint.price(), currentPricePoint.date(), null, null,
                daysObserved, advertisedDiscountPercent, promotionDaysPercent, currentPricePoint.priceReducedSince());
    }
}
