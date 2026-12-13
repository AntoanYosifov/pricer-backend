package com.antdevrealm.pricer_backend.ingestion.spar;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("spar.api")
public record SparApiProperties(
        String priceUrl,
        @DefaultValue("pricer-backend (+https://github.com/AntoanYosifov/pricer-backend)") String userAgent,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout
) {
}
