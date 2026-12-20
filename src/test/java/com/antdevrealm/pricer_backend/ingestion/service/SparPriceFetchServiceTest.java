package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceFetchException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;
import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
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
        assertThat(progress.observations).extracting(PriceObservationDto::status)
                .containsExactly(PriceObservationStatus.OK, PriceObservationStatus.UNAVAILABLE);
        for (int i = 0; i < 2; i++) {
            PriceObservationDto observation = progress.observations.get(i);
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
        assertThat(progress.observations).hasSize(1);
        assertThat(progress.failed).isEqualTo(1);
        verify(source, never()).fetch("c", OUTLET);
    }

    @Test
    void goesOnAfterAnyOtherFailedRequest() throws InterruptedException {
        SparPriceFetchException unavailable = failedRequest(503);
        when(source.fetch("a", OUTLET)).thenThrow(unavailable);
        when(source.fetch("b", OUTLET)).thenReturn(priced("1.70", null));

        assertThat(service(Duration.ZERO, 0).fetchAll(context("a", "b"), progress)).isNull();
        assertThat(progress.observations).hasSize(1);
        assertThat(progress.minRemaining).isNull();
    }

    @Test
    void stopsBelowTheBudgetFloorButNotAtIt() throws InterruptedException {
        when(source.fetch("a", OUTLET)).thenReturn(priced("1.70", 50));
        when(source.fetch("b", OUTLET)).thenReturn(priced("1.80", 49));

        String stopReason = service(Duration.ZERO, 50).fetchAll(context("a", "b", "c"), progress);

        assertThat(stopReason).contains("2 of 3").contains("49").contains("50");
        assertThat(progress.observations).hasSize(2);
        verify(source, never()).fetch("c", OUTLET);
    }

    @Test
    void doesNotWaitBeforeTheFirstRequestOrAfterTheLast() {
        when(source.fetch("only", OUTLET)).thenReturn(priced("1.70", 90));

        assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> service(Duration.ofHours(1), 0).fetchAll(context("only"), progress));
        assertThat(progress.observations).hasSize(1);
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
        assertThat(progress.observations).hasSize(1);
        verify(source, never()).fetch("b", OUTLET);
    }

    private SparPriceFetchService service(Duration delay, int floor) {
        return new SparPriceFetchService(source, new SparIngestionProperties(delay, floor), CLOCK);
    }

    private static RunContext context(String... articleIds) {
        List<ListingDto> listings = Stream.of(articleIds).map(id -> new ListingDto(UUID.randomUUID(), id)).toList();
        return new RunContext(UUID.randomUUID(), UUID.randomUUID(), OUTLET, listings, RUN_DAY);
    }

    private static SparPriceFetchException failedRequest(int httpStatus) {
        SparPriceFetchException failure = mock(SparPriceFetchException.class);
        when(failure.httpStatus()).thenReturn(httpStatus);
        when(failure.remainingRequests()).thenReturn(null);
        return failure;
    }

    private static SparPriceResponse priced(String price, Integer remaining, String... warnings) {
        BigDecimal amount = new BigDecimal(price);
        return new SparPriceResponse.Priced(new SparPriceDto("x", amount, amount, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, List.of(warnings)), remaining);
    }
}
