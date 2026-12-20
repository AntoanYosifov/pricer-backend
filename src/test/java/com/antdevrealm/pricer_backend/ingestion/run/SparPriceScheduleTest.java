package com.antdevrealm.pricer_backend.ingestion.run;

import com.antdevrealm.pricer_backend.ingestion.service.SparPriceIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SparPriceScheduleTest {

    private final SparPriceIngestionService runner = mock(SparPriceIngestionService.class);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(SparPriceIngestionService.class, () -> runner)
            .withUserConfiguration(SparPriceSchedule.class)
            .withPropertyValues("pricer.ingestion.spar.cron=0 30 6 * * *");

    @Test
    void offWhenTheFlagIsMissing() {
        context.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(SparPriceSchedule.class);
            assertThat(ctx).doesNotHaveBean(ScheduledTaskHolder.class);
        });
    }

    @Test
    void offWhenTheFlagIsFalse() {
        context.withPropertyValues("pricer.ingestion.spar.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(SparPriceSchedule.class));
    }

    @Test
    void onSchedulesOneCronTaskInViennaTime() {
        context.withPropertyValues("pricer.ingestion.spar.enabled=true").run(ctx -> {
            assertThat(ctx).hasSingleBean(SparPriceSchedule.class);
            var tasks = ctx.getBean(ScheduledTaskHolder.class).getScheduledTasks();
            assertThat(tasks).hasSize(1);
            CronTask task = (CronTask) tasks.iterator().next().getTask();
            assertThat(task.getExpression()).isEqualTo("0 30 6 * * *");
            Clock midnightUtc = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);
            assertThat(task.getTrigger().nextExecution(new SimpleTriggerContext(midnightUtc)))
                    .isEqualTo(Instant.parse("2026-12-14T05:30:00Z"));
        });
    }

    @Test
    void scheduledMethodRunsTheRunner() {
        new SparPriceSchedule(runner).runDaily();

        verify(runner).run();
    }
}
