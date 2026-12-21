package com.antdevrealm.pricer_backend.badge.value;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * @param windowDays  how many days of history count, today included
 * @param minimumDays how many days the usual price needs before we judge
 * @param bandPercent how far from the usual price still reads as normal
 */
public record BadgeThresholds(int windowDays, int minimumDays, BigDecimal bandPercent) {

    public static final BadgeThresholds DEFAULT = new BadgeThresholds(90, 14, new BigDecimal("10"));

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
    }
}
