package com.antdevrealm.pricer_backend.api.dto;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;

import java.math.BigDecimal;

public record BadgeDto(BadgeType type, BigDecimal usualPrice, BigDecimal percentBelowUsual) {
}
