package com.antdevrealm.pricer_backend.ingestion.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class SparIngestionPropertiesTest {

    @Test
    void refusesSettingsThatWouldSwitchOffTheLimits() {
        assertThatNullPointerException().isThrownBy(() -> new SparIngestionProperties(null, 0))
                .withMessage("requestDelay");
        assertThatIllegalArgumentException().isThrownBy(() -> new SparIngestionProperties(Duration.ofSeconds(-2), 0))
                .withMessageContaining("requestDelay");
        assertThatIllegalArgumentException().isThrownBy(() -> new SparIngestionProperties(Duration.ZERO, -1))
                .withMessageContaining("remainingRequestsFloor");
    }

    @Test
    void acceptsZero() {
        assertThatCode(() -> new SparIngestionProperties(Duration.ZERO, 0)).doesNotThrowAnyException();
    }
}
