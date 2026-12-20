package com.antdevrealm.pricer_backend.ingestion.run;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.ingestion.service.SparIngestionProperties;
import com.antdevrealm.pricer_backend.ingestion.service.SparPriceIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #30, "Opt-in": with the shipped defaults nothing is scheduled, yet the runner stays callable. */
@IntegrationTest
class SparIngestionWiringTest {

    @Autowired
    ApplicationContext context;

    @Autowired
    SparIngestionProperties properties;

    @Test
    void theRunnerIsABeanEvenWhenTheScheduleIsOff() {
        assertThat(context.getBeansOfType(SparPriceIngestionService.class)).hasSize(1);
    }

    @Test
    void withTheDefaultFlagNoScheduleBeanExists() {
        assertThat(context.getBeansOfType(SparPriceSchedule.class)).isEmpty();
    }

    @Test
    void withTheDefaultFlagNothingIsScheduledAtAll() {
        context.getBeansOfType(ScheduledTaskHolder.class)
                .forEach((name, holder) -> assertThat(holder.getScheduledTasks()).as(name).isEmpty());
    }

    @Test
    void propertiesAreBoundFromTheApplicationPropertiesFiles() {
        // application-test.properties pins the delay to 0s; application.properties pins the floor to 100
        assertThat(properties.requestDelay()).isEqualTo(Duration.ZERO);
        assertThat(properties.remainingRequestsFloor()).isEqualTo(100);
    }
}
