package com.antdevrealm.pricer_backend.ingestion.spar;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("spar.api")
public record SparApiProperties(
        String priceUrl,
        String userAgent,
        Duration connectTimeout,
        Duration readTimeout
) {
}
