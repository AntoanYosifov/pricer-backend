package com.antdevrealm.pricer_backend.ingestion.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

@ConfigurationProperties("pricer.ingestion.spar")
public record SparIngestionProperties(
        Duration requestDelay,
        int remainingRequestsFloor,
        int minPricedPercent
) {

    public SparIngestionProperties {
        Objects.requireNonNull(requestDelay, "requestDelay");
        if (requestDelay.isNegative()) {
            throw new IllegalArgumentException("requestDelay must not be negative, was " + requestDelay);
        }
        if (remainingRequestsFloor < 0) {
            throw new IllegalArgumentException("remainingRequestsFloor must be >= 0, was " + remainingRequestsFloor);
        }
        if (minPricedPercent < 1 || minPricedPercent > 100) {
            throw new IllegalArgumentException("minPricedPercent must be 1 to 100, was " + minPricedPercent);
        }
    }
}
