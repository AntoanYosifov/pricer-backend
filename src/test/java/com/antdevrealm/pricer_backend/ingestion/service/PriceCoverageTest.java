package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PriceCoverageTest {

    @ParameterizedTest
    @CsvSource({"15, 12, 80", "15, 15, 100", "3, 2, 66", "4, 1, 25", "50000000, 40000000, 80"})
    void enoughAtOrAboveTheMinimum(int expected, int priced, int minPercent) {
        assertThat(new PriceCoverage(expected, priced, 0, expected - priced).shortfall(minPercent)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"15, 11, 80", "15, 14, 100", "3, 2, 67", "4, 0, 1", "50000000, 39999999, 80"})
    void tooFewBelowTheMinimum(int expected, int priced, int minPercent) {
        assertThat(new PriceCoverage(expected, priced, 0, expected - priced).shortfall(minPercent)).isNotNull();
    }

    @Test
    void theReasonNamesEveryCount() {
        assertThat(new PriceCoverage(15, 9, 4, 2).shortfall(80))
                .isEqualTo("only 9 of 15 listings priced, below the minimum of 80%: 4 unavailable, 2 failed");
    }

    @Test
    void nothingToFetchIsAShortfall() {
        assertThat(new PriceCoverage(0, 0, 0, 0).shortfall(1)).isEqualTo("no listings to fetch");
    }

    @Test
    void countsOnlyRealPricesAsPriced() {
        List<ListingDto> listings = Stream.of("a", "b", "c", "d", "e", "f", "g")
                .map(id -> new ListingDto(UUID.randomUUID(), id)).toList();
        RunContext context = new RunContext(UUID.randomUUID(), UUID.randomUUID(), "1", listings,
                LocalDate.of(2026, 12, 14));
        FetchProgress progress = new FetchProgress();
        progress.seen = 7;
        progress.failed = 1;
        Stream.of(PriceObservationStatus.OK, PriceObservationStatus.UNAVAILABLE, PriceObservationStatus.OK,
                PriceObservationStatus.UNAVAILABLE, PriceObservationStatus.OK, PriceObservationStatus.OK)
                .map(PriceCoverageTest::observation).forEach(progress.observations::add);

        assertThat(PriceCoverage.of(context, progress)).isEqualTo(new PriceCoverage(7, 4, 2, 1));
    }

    private static PriceObservationDto observation(PriceObservationStatus status) {
        PriceObservationDto observation = mock(PriceObservationDto.class);
        when(observation.status()).thenReturn(status);
        return observation;
    }
}
