package com.antdevrealm.pricer_backend.ingestion.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceFetchException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.antdevrealm.pricer_backend.ingestion.service.SparPriceResponses.priced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Timeout(10)
class SparPriceFetchServiceTest {

    private static final String OUTLET = "1";
    private static final Instant FETCHED_AT = Instant.parse("2026-12-14T05:30:00Z");
    private static final Clock CLOCK = Clock.fixed(FETCHED_AT, ZoneId.of("Europe/Vienna"));
    private static final LocalDate RUN_DAY = LocalDate.of(2026, 12, 13);

    private final SparPriceSource source = mock(SparPriceSource.class);
    private final FetchProgress progress = new FetchProgress();

    @Test
    void sortsEveryAnswerIntoAPriceAnUnavailableRowOrAFailure() throws InterruptedException {
        when(source.fetch("priced", OUTLET)).thenReturn(priced("1.70", 90, "first", "second"));
        when(source.fetch("none", OUTLET)).thenReturn(new SparPriceResponse.NoPrice("none", 80));
        when(source.fetch("broken", OUTLET)).thenThrow(new IllegalStateException("boom"));
        RunContext context = context("priced", "none", "broken");

        String stopReason = service(Duration.ZERO, 0).fetchAll(context, progress);

        assertThat(stopReason).isNull();
        assertThat(progress.seen).isEqualTo(3);
        assertThat(progress.failed).isEqualTo(1);
        assertThat(progress.warnings).isEqualTo(2);
        assertThat(progress.minRemaining).isEqualTo(80);
        assertThat(progress.priceObservationDtos).extracting(PriceObservationDto::status)
                .containsExactly(PriceObservationStatus.OK, PriceObservationStatus.UNAVAILABLE);
        for (int i = 0; i < 2; i++) {
            PriceObservationDto observation = progress.priceObservationDtos.get(i);
            assertThat(observation.retailerProductId()).isEqualTo(context.listings().get(i).retailerProductId());
            assertThat(observation.outletId()).isEqualTo(context.outletId());
            assertThat(observation.ingestionRunId()).isEqualTo(context.runId());
            assertThat(observation.observedOn()).isEqualTo(RUN_DAY);
            assertThat(observation.fetchedAt()).isEqualTo(FETCHED_AT);
        }
    }

    @Test
    void stopsAtTooManyRequestsAndKeepsWhatItHas() throws InterruptedException {
        when(source.fetch("a", OUTLET)).thenReturn(priced("1.70", 90));
        SparPriceFetchException tooManyRequests = failedRequest(429);
        when(source.fetch("b", OUTLET)).thenThrow(tooManyRequests);

        String stopReason = service(Duration.ZERO, 0).fetchAll(context("a", "b", "c"), progress);

        assertThat(stopReason).contains("2 of 3").contains("429");
        assertThat(progress.priceObservationDtos).hasSize(1);
        assertThat(progress.failed).isEqualTo(1);
        verify(source, never()).fetch("c", OUTLET);
    }

    @Test
    void namesTooManyRequestsAsTheReasonEvenWhenTheBudgetIsAlsoUsedUp() throws InterruptedException {
        SparPriceFetchException tooManyRequests = failedRequest(429);
        when(tooManyRequests.remainingRequests()).thenReturn(0);
        when(source.fetch("a", OUTLET)).thenThrow(tooManyRequests);

        assertThat(service(Duration.ZERO, 50).fetchAll(context("a", "b"), progress)).contains("429");
        assertThat(progress.minRemaining).isZero();
    }

    @Test
    void stampsEveryObservationWithTheTimeOfItsOwnAnswer() throws InterruptedException {
        AtomicReference<Instant> now = new AtomicReference<>(FETCHED_AT);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        when(source.fetch(anyString(), eq(OUTLET))).thenAnswer(call -> {
            now.updateAndGet(time -> time.plusSeconds(5));
            return priced("1.70", 90);
        });

        new SparPriceFetchService(source, new SparIngestionProperties(Duration.ZERO, 0, 1), clock)
                .fetchAll(context("a", "b"), progress);

        assertThat(progress.priceObservationDtos).extracting(PriceObservationDto::fetchedAt)
                .containsExactly(FETCHED_AT.plusSeconds(5), FETCHED_AT.plusSeconds(10));
    }

    @Test
    void logsWhichArticleWasSkippedAndWhy() throws InterruptedException {
        when(source.fetch("broken", OUTLET)).thenThrow(new IllegalStateException("boom"));

        List<ILoggingEvent> events = logged(() -> service(Duration.ZERO, 0).fetchAll(context("broken"), progress));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("broken").contains("boom");
        });
    }

    /** A timeout or a broken connection has no HTTP status. */
    @ParameterizedTest
    @NullSource
    @ValueSource(ints = 503)
    void goesOnAfterAnyOtherFailedRequest(Integer httpStatus) throws InterruptedException {
        SparPriceFetchException unavailable = failedRequest(httpStatus);
        when(source.fetch("a", OUTLET)).thenThrow(unavailable);
        when(source.fetch("b", OUTLET)).thenReturn(priced("1.70", null));

        assertThat(service(Duration.ZERO, 0).fetchAll(context("a", "b"), progress)).isNull();
        assertThat(progress.priceObservationDtos).hasSize(1);
        assertThat(progress.minRemaining).isNull();
    }

    @Test
    void stopsBelowTheBudgetFloorButNotAtIt() throws InterruptedException {
        when(source.fetch("a", OUTLET)).thenReturn(priced("1.70", 50));
        when(source.fetch("b", OUTLET)).thenReturn(priced("1.80", 49));

        String stopReason = service(Duration.ZERO, 50).fetchAll(context("a", "b", "c"), progress);

        assertThat(stopReason).contains("2 of 3").contains("49").contains("50");
        assertThat(progress.priceObservationDtos).hasSize(2);
        verify(source, never()).fetch("c", OUTLET);
    }

    @Test
    void theBudgetFloorOnTheLastListingOnlyWarns() throws InterruptedException {
        when(source.fetch("a", OUTLET)).thenReturn(priced("1.70", 50));
        when(source.fetch("b", OUTLET)).thenReturn(priced("1.80", 49));

        List<ILoggingEvent> events = logged(() ->
                assertThat(service(Duration.ZERO, 50).fetchAll(context("a", "b"), progress)).isNull());

        assertThat(progress.priceObservationDtos).hasSize(2);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("last").contains("49").contains("50");
        });
    }

    @Test
    void tooManyRequestsOnTheLastListingOnlyWarns() throws InterruptedException {
        when(source.fetch("a", OUTLET)).thenReturn(priced("1.70", 90));
        SparPriceFetchException tooManyRequests = failedRequest(429);
        when(source.fetch("b", OUTLET)).thenThrow(tooManyRequests);

        List<ILoggingEvent> events = logged(() ->
                assertThat(service(Duration.ZERO, 0).fetchAll(context("a", "b"), progress)).isNull());

        assertThat(progress.seen).isEqualTo(2);
        assertThat(progress.failed).isEqualTo(1);
        assertThat(events).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message).contains("last").contains("429"));
    }

    @Test
    void doesNotWaitBeforeTheFirstRequestOrAfterTheLast() {
        when(source.fetch("only", OUTLET)).thenReturn(priced("1.70", 90));

        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> service(Duration.ofHours(1), 0).fetchAll(context("only"), progress));
        assertThat(progress.priceObservationDtos).hasSize(1);
    }

    @Test
    void anInterruptedWaitKeepsTheProgressMadeSoFar() {
        when(source.fetch("a", OUTLET)).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return priced("1.70", 90);
        });

        assertThatThrownBy(() -> service(Duration.ofHours(1), 0).fetchAll(context("a", "b"), progress))
                .isInstanceOf(InterruptedException.class);

        assertThat(progress.seen).isEqualTo(1);
        assertThat(progress.priceObservationDtos).hasSize(1);
        verify(source, never()).fetch("b", OUTLET);
    }

    private interface Fetch {
        void run() throws InterruptedException;
    }

    private static List<ILoggingEvent> logged(Fetch fetch) throws InterruptedException {
        Logger logger = (Logger) LoggerFactory.getLogger(SparPriceFetchService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            fetch.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list;
    }

    private SparPriceFetchService service(Duration delay, int floor) {
        return new SparPriceFetchService(source, new SparIngestionProperties(delay, floor, 1), CLOCK);
    }

    private static RunContext context(String... articleIds) {
        List<ListingDto> listings = Stream.of(articleIds).map(id -> new ListingDto(UUID.randomUUID(), id)).toList();
        return new RunContext(UUID.randomUUID(), UUID.randomUUID(), OUTLET, listings, RUN_DAY);
    }

    private static SparPriceFetchException failedRequest(Integer httpStatus) {
        SparPriceFetchException failure = mock(SparPriceFetchException.class);
        when(failure.httpStatus()).thenReturn(httpStatus);
        when(failure.remainingRequests()).thenReturn(null);
        return failure;
    }
}
