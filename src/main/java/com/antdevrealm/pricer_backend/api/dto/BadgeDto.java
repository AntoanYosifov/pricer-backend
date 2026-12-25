package com.antdevrealm.pricer_backend.api.dto;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;

import java.math.BigDecimal;

/**
 * {@code percentBelowUsual} is negative when the price is above the usual one. {@code NO_CURRENT_PRICE} covers a product
 * that is unavailable or was never seen, and also a price that is shown but too old to judge.
 */
public record BadgeDto(BadgeType type, BigDecimal usualPrice, BigDecimal percentBelowUsual) {
}
