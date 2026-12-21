package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * How good the current price is, with the numbers behind the answer. A number we can't state honestly is {@code null}.
 *
 * @param percentBelowUsual negative when the price is above the usual one
 * @param daysObserved      the days {@code usualPrice} is built from, so without the current promotion
 * @param priceReducedSince the store's own claim, never used for the badge
 */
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
}
