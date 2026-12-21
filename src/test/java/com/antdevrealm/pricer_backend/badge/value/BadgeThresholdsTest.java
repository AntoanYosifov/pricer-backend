package com.antdevrealm.pricer_backend.badge.value;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BadgeThresholdsTest {

    @Test
    void defaultsAreNinetyDaysFourteenDaysAndTenPercent() {
        assertThat(BadgeThresholds.DEFAULT.windowDays()).isEqualTo(90);
        assertThat(BadgeThresholds.DEFAULT.minimumDays()).isEqualTo(14);
        assertThat(BadgeThresholds.DEFAULT.bandPercent()).isEqualByComparingTo("10");
    }

    @Test
    void theSmallestAllowedValuesAreAccepted() {
        BadgeThresholds badgeThresholds = new BadgeThresholds(1, 1, BigDecimal.ZERO);

        assertThat(badgeThresholds.windowDays()).isEqualTo(1);
    }

    @Test
    void valuesThatCanNeverWorkAreRefused() {
        assertRefused(90, 0, "10", "minimumDays must be >= 1, was 0");
        assertRefused(13, 14, "10", "windowDays must be >= minimumDays, was 13 < 14");
        assertRefused(90, 14, "-1", "bandPercent must be >= 0, was -1");
    }

    private static void assertRefused(int windowDays, int minimumDays, String bandPercent, String message) {
        assertThatThrownBy(() -> new BadgeThresholds(windowDays, minimumDays, new BigDecimal(bandPercent)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }
}
