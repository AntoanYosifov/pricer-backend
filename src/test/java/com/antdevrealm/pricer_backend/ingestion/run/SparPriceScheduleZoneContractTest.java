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

/** The cron zone is Europe/Vienna with daylight saving, not a fixed offset. */
class SparPriceScheduleZoneContractTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(SparPriceIngestionService.class, () -> mock(SparPriceIngestionService.class))
            .withUserConfiguration(SparPriceSchedule.class)
            .withPropertyValues("pricer.ingestion.spar.enabled=true", "pricer.ingestion.spar.cron=0 30 6 * * *");

    private Instant next(String from) {
        Instant[] result = new Instant[1];
        context.run(ctx -> {
            CronTask task = (CronTask) ctx.getBean(ScheduledTaskHolder.class).getScheduledTasks().iterator().next().getTask();
            result[0] = task.getTrigger().nextExecution(new SimpleTriggerContext(Clock.fixed(Instant.parse(from), ZoneOffset.UTC)));
        });
        return result[0];
    }

    @Test
    void summerRunsAtHalfPastSixCestWhichIsHalfPastFourUtc() {
        assertThat(next("2026-07-01T00:00:00Z")).isEqualTo(Instant.parse("2026-07-01T04:30:00Z"));
    }

    @Test
    void theSpringForwardDayStillRunsAtHalfPastSixLocalTime() {
        assertThat(next("2026-03-29T00:00:00Z")).isEqualTo(Instant.parse("2026-03-29T04:30:00Z"));
    }

    @Test
    void justAfterTheViennaRunTimeTheNextRunIsTomorrow() {
        assertThat(next("2026-12-14T05:30:01Z")).isEqualTo(Instant.parse("2026-12-15T05:30:00Z"));
    }
}
