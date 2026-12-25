package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/** Holds the badge limits outside the badge package, which stays free of Spring. */
@ConfigurationProperties("pricer.badge")
public record BadgeProperties(int windowDays, int minimumDays, BigDecimal bandPercent, int maximumAgeDays) {

    /** Building the thresholds once here stops the app at startup if a limit can't work. */
    public BadgeProperties {
        new BadgeThresholds(windowDays, minimumDays, bandPercent, maximumAgeDays);
    }

    BadgeThresholds toBadgeThresholds() {
        return new BadgeThresholds(windowDays, minimumDays, bandPercent, maximumAgeDays);
    }
}
