package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Contract tests for the {@code pricer.ingestion.spar.min-priced-percent} setting of issue #39: the key, the default
 * of 80 and the refusal of values outside 1-100 at startup (a failed bind is a failed startup).
 */
@IntegrationTest
class SparIngestionPropertiesContractTest {

    private static final String PREFIX = "pricer.ingestion.spar";

    private static SparIngestionProperties bind(Map<String, String> source) {
        return new Binder(new MapConfigurationPropertySource(source)).bind(PREFIX, SparIngestionProperties.class).get();
    }

    @Test
    void theKeyMinPricedPercentFillsMinPricedPercent() {
        SparIngestionProperties bound = bind(Map.of(
                PREFIX + ".request-delay", "2s",
                PREFIX + ".remaining-requests-floor", "100",
                PREFIX + ".min-priced-percent", "65"));

        assertThat(bound.minPricedPercent()).isEqualTo(65);
        assertThat(bound.remainingRequestsFloor()).isEqualTo(100);
        assertThat(bound.requestDelay()).isEqualTo(Duration.ofSeconds(2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "101", "1000"})
    void aValueOutsideOneToHundredIsRefusedWhileBindingNamingTheSetting(String value) {
        assertThatThrownBy(() -> bind(Map.of(
                PREFIX + ".request-delay", "2s",
                PREFIX + ".remaining-requests-floor", "100",
                PREFIX + ".min-priced-percent", value)))
                .isInstanceOf(BindException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .rootCause().hasMessageContaining("minPricedPercent").hasMessageContaining(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "80", "100"})
    void theLimitsOfTheRangeAreAccepted(String value) {
        assertThat(bind(Map.of(
                PREFIX + ".request-delay", "2s",
                PREFIX + ".remaining-requests-floor", "100",
                PREFIX + ".min-priced-percent", value)).minPricedPercent()).isEqualTo(Integer.parseInt(value));
    }

    @Test
    void aNonNumberIsRefusedWhileBinding() {
        assertThatThrownBy(() -> bind(Map.of(
                PREFIX + ".request-delay", "2s",
                PREFIX + ".remaining-requests-floor", "100",
                PREFIX + ".min-priced-percent", "eighty")))
                .isInstanceOf(BindException.class);
    }

    @Autowired SparIngestionProperties properties;

    @Test
    void theApplicationConfigurationShipsAnEightyPercentMinimum() {
        assertThat(properties.minPricedPercent()).isEqualTo(80);
    }
}
