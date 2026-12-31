package com.antdevrealm.pricer_backend.trend.run;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.service.PriceIndexImportService;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaProperties;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PriceIndexScheduleTest {

    private final PriceIndexImportService importService = mock(PriceIndexImportService.class);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(PriceIndexImportService.class, () -> importService)
            .withUserConfiguration(PriceIndexSchedule.class)
            .withPropertyValues("pricer.price-index.initial-delay=1m", "pricer.price-index.interval=24h");

    @Test
    void offUnlessTheFlagIsTrue() {
        context.run(ctx -> assertThat(ctx).doesNotHaveBean(PriceIndexSchedule.class));
        context.withPropertyValues("pricer.price-index.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(PriceIndexSchedule.class));
    }

    @Test
    void onRunsSoonAfterTheStartAndThenDaily() {
        context.withPropertyValues("pricer.price-index.enabled=true").run(ctx -> {
            var tasks = ctx.getBean(ScheduledTaskHolder.class).getScheduledTasks();
            assertThat(tasks).singleElement().satisfies(scheduledTask -> {
                FixedDelayTask task = (FixedDelayTask) scheduledTask.getTask();
                assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(1));
                assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofDays(1));
            });
        });
    }

    @Test
    void theScheduledMethodRunsTheImport() {
        new PriceIndexSchedule(importService).runDaily();

        verify(importService).run();
    }

    @Nested
    @IntegrationTest
    class WithTheShippedDefaults {

        @Autowired
        ApplicationContext context;
        @Autowired
        Environment environment;
        @Autowired
        StatistikAustriaProperties properties;

        @Test
        void nothingIsScheduledAndTheSettingsAreBound() {
            assertThat(context.getBeansOfType(PriceIndexSchedule.class)).isEmpty();
            assertThat(properties.valuesUrl()).startsWith("https://data.statistik.gv.at/");
            assertThat(properties.groupsUrl()).startsWith("https://data.statistik.gv.at/");
            assertThat(properties.userAgent()).startsWith("pricer-backend");
        }

        @Test
        void eachScheduleHasItsOwnThread() {
            assertThat(environment.getProperty("spring.task.scheduling.pool.size", Integer.class)).isEqualTo(2);
        }
    }
}
