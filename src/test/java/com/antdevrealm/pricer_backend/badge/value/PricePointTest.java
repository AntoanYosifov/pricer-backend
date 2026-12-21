package com.antdevrealm.pricer_backend.badge.value;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PricePointTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);

    @Test
    void aPointWithoutPriceIsNotPriced() {
        assertThat(new PricePoint(DATE, null, null, null, null).isPriced()).isFalse();
    }

    @Test
    void aPointWithPriceIsPriced() {
        assertThat(new PricePoint(DATE, new BigDecimal("1.00"), null, null, null).isPriced()).isTrue();
    }

    @Test
    void aZeroOrNegativePriceIsRefusedBecauseAGapIsNotAZero() {
        for (String price : new String[]{"0.00", "-0.01"}) {
            assertThatThrownBy(() -> new PricePoint(DATE, new BigDecimal(price), null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("price must be > 0, was " + price);
        }
    }

    @Test
    void aMissingDateIsRefused() {
        assertThatThrownBy(() -> new PricePoint(null, new BigDecimal("1.00"), null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("date");
    }

    @Test
    void onlyAnExplicitTrueFlagIsAKnownPromotion() {
        BigDecimal price = new BigDecimal("1.00");

        assertThat(new PricePoint(DATE, price, null, Boolean.TRUE, null).isKnownPromotion()).isTrue();
        assertThat(new PricePoint(DATE, price, null, Boolean.FALSE, null).isKnownPromotion()).isFalse();
        assertThat(new PricePoint(DATE, price, null, null, null).isKnownPromotion()).isFalse();
    }
}
