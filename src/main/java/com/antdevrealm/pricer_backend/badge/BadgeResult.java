package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BadgeResult(
        BadgeType badgeType,
        BigDecimal currentPrice,
        LocalDate pricedOn,
        BigDecimal usualPrice,
        BigDecimal percentBelowUsual,
        // Leaves out the current promotion, like usualPrice.
        int daysObserved,
        BigDecimal advertisedDiscountPercent,
        BigDecimal promotionDaysPercent,
        LocalDate priceReducedSince) {
}
