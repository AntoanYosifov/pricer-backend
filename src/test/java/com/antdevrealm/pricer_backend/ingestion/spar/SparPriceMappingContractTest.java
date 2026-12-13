package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.observation.ObservedPrice;
import com.antdevrealm.pricer_backend.price.model.PriceObservationStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Adversarial contract tests, independent of SparPriceTest.
class SparPriceMappingContractTest {

    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID OUTLET = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 13);
    private static final Instant FETCHED = Instant.parse("2026-12-13T05:00:00Z");

    private static SparPrice spar(BigDecimal price, BigDecimal regular) {
        return new SparPrice("2020004166917", price, regular, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, List.of());
    }

    @Test
    void aMissingPriceMapsToAnUnavailableObservationKeepingTheOtherPrices() {
        ObservedPrice observed = spar(null, new BigDecimal("2.49"))
                .toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN);

        assertThat(observed.price()).isNull();
        assertThat(observed.status()).isEqualTo(PriceObservationStatus.UNAVAILABLE);
        assertThat(observed.regularPrice()).isEqualByComparingTo("2.49");
    }

    @Test
    void aZeroPriceMapsToOk() {
        ObservedPrice observed = spar(new BigDecimal("0.00"), null)
                .toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN);

        assertThat(observed.status()).isEqualTo(PriceObservationStatus.OK);
    }

    @Test
    void aNegativePriceIsRefusedNotClamped() {
        assertThatThrownBy(() -> spar(new BigDecimal("-1.00"), null).toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("price");
    }

    @Test
    void aPriceWithTooManyDecimalsIsRefusedNotRounded() {
        assertThatThrownBy(() -> spar(new BigDecimal("1.999"), null).toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("numeric(10,2)");
    }

    @Test
    void aPriceKeepsItsScaleWithoutPaddingToTwoDecimals() {
        BigDecimal oneDecimal = new BigDecimal("1.7");

        ObservedPrice observed = spar(oneDecimal, null).toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN);

        assertThat(observed.price()).isSameAs(oneDecimal);
        assertThat(observed.price().scale()).isEqualTo(1);
    }

    @Test
    void eachMissingKeyIsRefusedNamingIt() {
        SparPrice spar = spar(new BigDecimal("1.99"), null);

        assertThatNullPointerException()
                .isThrownBy(() -> spar.toObservedPrice(null, OUTLET, DAY, FETCHED, RUN)).withMessage("retailerProductId");
        assertThatNullPointerException()
                .isThrownBy(() -> spar.toObservedPrice(PRODUCT, null, DAY, FETCHED, RUN)).withMessage("outletId");
        assertThatNullPointerException()
                .isThrownBy(() -> spar.toObservedPrice(PRODUCT, OUTLET, null, FETCHED, RUN)).withMessage("observedOn");
        assertThatNullPointerException()
                .isThrownBy(() -> spar.toObservedPrice(PRODUCT, OUTLET, DAY, null, RUN)).withMessage("fetchedAt");
        assertThatNullPointerException()
                .isThrownBy(() -> spar.toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, null)).withMessage("ingestionRunId");
    }

    @Test
    void mappingTheSameSparPriceTwiceGivesEqualRecords() {
        SparPrice spar = spar(new BigDecimal("1.99"), new BigDecimal("2.49"));

        assertThat(spar.toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN))
                .isEqualTo(spar.toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN));
    }

    @Test
    void theObservationDayComesFromTheCallerNotFromTheSourcePriceDate() {
        SparPrice spar = new SparPrice("2020004166917", new BigDecimal("1.99"), null, null, null, null, null,
                DAY.minusDays(3), null, null, null, null, null, null, null, null, null, List.of());

        ObservedPrice observed = spar.toObservedPrice(PRODUCT, OUTLET, DAY, FETCHED, RUN);

        assertThat(observed.observedOn()).isEqualTo(DAY);
        assertThat(observed.sourcePriceDate()).isEqualTo(DAY.minusDays(3));
    }
}
