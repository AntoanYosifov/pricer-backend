package com.antdevrealm.pricer_backend.ingestion.heartbeat;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("pricer.ingestion.heartbeat")
public record HeartbeatProperties(
        String url,
        Duration connectTimeout,
        Duration readTimeout
) {

    /** The URL is a secret: whoever has it can fake a healthy run. */
    @Override
    public String toString() {
        return "HeartbeatProperties[url=" + (url == null || url.isBlank() ? "not set" : "***")
                + ", connectTimeout=" + connectTimeout + ", readTimeout=" + readTimeout + "]";
    }
}
