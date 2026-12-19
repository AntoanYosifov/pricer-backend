package com.antdevrealm.pricer_backend.ingestion.heartbeat;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * Binds the real application.properties the way Boot does, to pin the configuration contract of #33: the URL comes
 * from PRICER_HEARTBEAT_URL and is empty by default.
 */
class HeartbeatPropertiesTest {

    private static final String PREFIX = "pricer.ingestion.heartbeat";

    private static HeartbeatProperties bind(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return Binder.get(environment).bind(PREFIX, HeartbeatProperties.class).get();
    }

    @Test
    void theUrlIsEmptyWhenTheVariableIsNotSet() {
        assertThat(bind(Map.of("PRICER_ENVIRONMENT_PROBE", "x")).url()).isNullOrEmpty();
    }

    @Test
    void theUrlComesFromPricerHeartbeatUrl() {
        HeartbeatProperties properties = bind(Map.of("PRICER_HEARTBEAT_URL", "https://hc-ping.example/abc-123"));

        assertThat(properties.url()).isEqualTo("https://hc-ping.example/abc-123");
    }

    @Test
    void theTimeoutsHaveBoundedDefaultsInTheProperties() {
        HeartbeatProperties properties = bind(Map.of("PRICER_ENVIRONMENT_PROBE", "x"));

        assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void theBoundPropertiesDoNotPrintTheUrl() {
        HeartbeatProperties properties = bind(Map.of("PRICER_HEARTBEAT_URL", "https://hc-ping.example/secret-uuid"));

        assertThat(properties.toString()).doesNotContain("secret-uuid");
    }
}
