package com.antdevrealm.pricer_backend.ingestion.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class RunCountsTest {

    @Test
    void rejectsEachNegativeCountNamingTheField() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RunCounts(-1, 0, 0, 0)).withMessageContaining("seen");
        assertThatIllegalArgumentException().isThrownBy(() -> new RunCounts(0, -1, 0, 0)).withMessageContaining("written");
        assertThatIllegalArgumentException().isThrownBy(() -> new RunCounts(0, 0, -1, 0)).withMessageContaining("failed");
        assertThatIllegalArgumentException().isThrownBy(() -> new RunCounts(0, 0, 0, -1)).withMessageContaining("warnings");
    }

    @Test
    void acceptsZeroAndNull() {
        assertThat(new RunCounts(0, 0, 0, 0).isComplete()).isTrue();
        assertThat(RunCounts.UNKNOWN.isComplete()).isFalse();
    }

    @Test
    void isCompleteOnlyWhenEveryCountIsKnown() {
        assertThat(new RunCounts(null, 1, 1, 1).isComplete()).isFalse();
        assertThat(new RunCounts(1, null, 1, 1).isComplete()).isFalse();
        assertThat(new RunCounts(1, 1, null, 1).isComplete()).isFalse();
        assertThat(new RunCounts(1, 1, 1, null).isComplete()).isFalse();
    }
}
