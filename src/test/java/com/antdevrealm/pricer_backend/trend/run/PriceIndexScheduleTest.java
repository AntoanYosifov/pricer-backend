package com.antdevrealm.pricer_backend.trend.run;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.service.PriceIndexImportService;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaProperties;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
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

    /** In a real environment, PRICER_PRICE_INDEX_ENABLED also sets pricer.price-index.enabled and beats the dev profile's file. */
    @Test
    void theDevProfileNeverImportsEvenWhenTheEnvironmentSwitchesItOn() {
        SystemEnvironmentPropertySource environmentVariables = new SystemEnvironmentPropertySource(
                "testEnvironment-systemEnvironment", Map.of("PRICER_PRICE_INDEX_ENABLED", "true"));
        ApplicationContextRunner switchedOn = new ApplicationContextRunner()
                .withBean(PriceIndexImportService.class, () -> importService)
                .withUserConfiguration(PriceIndexSchedule.class)
                .withPropertyValues("pricer.price-index.initial-delay=1h", "pricer.price-index.interval=24h");

        switchedOn.withInitializer(ctx -> ctx.getEnvironment().getPropertySources().addFirst(environmentVariables))
                .run(ctx -> assertThat(ctx).hasSingleBean(PriceIndexSchedule.class));
        switchedOn.withInitializer(ctx -> {
            ctx.getEnvironment().getPropertySources().addFirst(environmentVariables);
            ctx.getEnvironment().addActiveProfile("dev");
        }).run(ctx -> assertThat(ctx).doesNotHaveBean(PriceIndexSchedule.class));
    }

    // ---- adversarial addition (qa-tester, issue #66) ----

    /** Stands in for the daily price run. */
    static class OtherSchedule {

        private final CountDownLatch ran;

        OtherSchedule(CountDownLatch ran) {
            this.ran = ran;
        }

        @Scheduled(initialDelayString = "PT0.5S", fixedDelayString = "PT24H")
        void runDaily() {
            ran.countDown();
        }
    }

    @Test
    void aHangingImportDoesNotHoldUpAnotherSchedule() throws IOException {
        Properties shipped = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            shipped.load(in);
        }
        CountDownLatch importStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch otherRan = new CountDownLatch(1);
        doAnswer(invocation -> {
            importStarted.countDown();
            return release.await(20, TimeUnit.SECONDS);
        }).when(importService).run();

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withBean(PriceIndexImportService.class, () -> importService)
                .withBean(OtherSchedule.class, () -> new OtherSchedule(otherRan))
                .withUserConfiguration(PriceIndexSchedule.class)
                .withPropertyValues("pricer.price-index.enabled=true", "pricer.price-index.initial-delay=0s",
                        "pricer.price-index.interval=24h",
                        "spring.task.scheduling.pool.size=" + shipped.getProperty("spring.task.scheduling.pool.size"))
                .run(ctx -> {
                    try {
                        assertThat(importStarted.await(5, TimeUnit.SECONDS)).as("import started").isTrue();
                        assertThat(otherRan.await(5, TimeUnit.SECONDS)).as("other schedule ran meanwhile").isTrue();
                    } finally {
                        release.countDown();
                    }
                });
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
        void aSwitchedOnImportRunsSoonAfterTheStartAndThenDaily() {
            assertThat(environment.getProperty("pricer.price-index.initial-delay")).isEqualTo("1m");
            assertThat(environment.getProperty("pricer.price-index.interval")).isEqualTo("24h");
        }

        @Test
        void eachScheduleHasItsOwnThread() {
            assertThat(environment.getProperty("spring.task.scheduling.pool.size", Integer.class)).isEqualTo(2);
        }
    }
}
