package com.antdevrealm.pricer_backend.badge.value;

import java.math.BigDecimal;
import java.util.Objects;

public record BadgeThresholds(int windowDays, int minimumDays, BigDecimal bandPercent, int maximumAgeDays) {

    public BadgeThresholds {
        Objects.requireNonNull(bandPercent, "bandPercent");
        if (minimumDays < 1) {
            throw new IllegalArgumentException("minimumDays must be >= 1, was " + minimumDays);
        }
        if (windowDays < minimumDays) {
            throw new IllegalArgumentException(
                    "windowDays must be >= minimumDays, was " + windowDays + " < " + minimumDays);
        }
        if (bandPercent.signum() < 0) {
            throw new IllegalArgumentException("bandPercent must be >= 0, was " + bandPercent);
        }
        if (maximumAgeDays < 1) {
            throw new IllegalArgumentException("maximumAgeDays must be >= 1, was " + maximumAgeDays);
        }
    }
}
