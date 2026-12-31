package com.antdevrealm.pricer_backend.trend.statistikaustria;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("statistik-austria")
public record StatistikAustriaProperties(
        String valuesUrl,
        String groupsUrl,
        String userAgent,
        Duration connectTimeout,
        Duration readTimeout
) {
}
