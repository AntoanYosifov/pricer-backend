package com.antdevrealm.pricer_backend.ingestion.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class SparIngestionPropertiesTest {

    @Test
    void refusesSettingsThatWouldSwitchOffTheLimits() {
        assertThatNullPointerException().isThrownBy(() -> new SparIngestionProperties(null, 0, 80))
                .withMessage("requestDelay");
        assertThatIllegalArgumentException().isThrownBy(() -> new SparIngestionProperties(Duration.ofSeconds(-2), 0, 80))
                .withMessageContaining("requestDelay");
        assertThatIllegalArgumentException().isThrownBy(() -> new SparIngestionProperties(Duration.ZERO, -1, 80))
                .withMessageContaining("remainingRequestsFloor");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 101})
    void refusesAMinimumThatIsNoUsefulPercentage(int percent) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SparIngestionProperties(Duration.ZERO, 0, percent))
                .withMessageContaining("minPricedPercent").withMessageContaining(String.valueOf(percent));
    }

    @Test
    void acceptsTheLimitsOfEveryRange() {
        assertThatCode(() -> new SparIngestionProperties(Duration.ZERO, 0, 1)).doesNotThrowAnyException();
        assertThatCode(() -> new SparIngestionProperties(Duration.ZERO, 0, 100)).doesNotThrowAnyException();
    }
}
