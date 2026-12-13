package com.antdevrealm.pricer_backend.ingestion.spar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.antdevrealm.pricer_backend.IntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class SparIngestionWiringTest {

    @Autowired
    SparApiProperties properties;

    @Autowired
    SparPriceSource source;

    @Test
    void userAgentNamesTheProjectAndCarriesAContactUrlFromConfig() {
        assertThat(properties.userAgent()).isNotBlank().containsPattern("https?://");
    }

    @Test
    void timeoutsAreConfiguredAndPositive() {
        assertThat(properties.connectTimeout()).isGreaterThan(Duration.ZERO);
        assertThat(properties.readTimeout()).isGreaterThan(Duration.ZERO);
    }

    @Test
    void aClonedRepoHasNoLivePriceUrlAndFetchingRefusesWithoutTouchingTheNetwork() {
        assertThat(properties.priceUrl()).isNullOrEmpty();

        assertThatThrownBy(() -> source.fetch("2020001016297", "8999"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("opt-in");
    }
}
