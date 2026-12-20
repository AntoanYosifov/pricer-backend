package com.antdevrealm.pricer_backend.ingestion.dto;

import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Adversarial contract tests, independent of PriceObservationDtoTest.
class PriceObservationDtoContractTest {

    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID OUTLET = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 13);
    private static final Instant FETCHED = Instant.parse("2026-12-13T05:00:00Z");

    private static PriceObservationDto prices(BigDecimal price, BigDecimal regular, BigDecimal omnibus) {
        return new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                price, regular, omnibus, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private static PriceObservationDto sourceUnit(BigDecimal unitPrice, BigDecimal quantity) {
        return new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, unitPrice, quantity, "KG",
                null, null, null, null, null, null, null, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.999", "0.001", "100000000.00", "1E+8"})
    void regularPriceThatDoesNotFitTheMoneyColumnIsRefusedNamingTheField(String value) {
        assertThatThrownBy(() -> prices(new BigDecimal("1.00"), new BigDecimal(value), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("regularPrice");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.999", "0.001", "100000000.00", "1E+8"})
    void omnibusPriceThatDoesNotFitTheMoneyColumnIsRefusedNamingTheField(String value) {
        assertThatThrownBy(() -> prices(new BigDecimal("1.00"), null, new BigDecimal(value)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omnibusPrice");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.000", "0E-10", "99999999.990", "1E+7", "12.50"})
    void everyPriceKindAcceptsAValueThatFitsWithoutRounding(String value) {
        BigDecimal v = new BigDecimal(value);

        PriceObservationDto observed = prices(v, v, v);

        assertThat(observed.price()).isSameAs(v);
        assertThat(observed.regularPrice()).isSameAs(v);
        assertThat(observed.omnibusPrice()).isSameAs(v);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "-1E+2", "-99999999.99", "-1"})
    void aNegativePriceIsRefusedAsNegativeNotAsSomethingElse(String value) {
        BigDecimal negative = new BigDecimal(value);

        assertThatThrownBy(() -> prices(negative, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("price")
                .hasMessageNotContaining("regularPrice")
                .hasMessageNotContaining("omnibusPrice");
        assertThatThrownBy(() -> prices(null, negative, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("regularPrice");
        assertThatThrownBy(() -> prices(null, null, negative))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omnibusPrice");
    }

    @Test
    void aRegularAndOmnibusPriceWithoutAPriceIsUnavailable() {
        PriceObservationDto observed = prices(null, new BigDecimal("2.49"), new BigDecimal("1.89"));

        assertThat(observed.status()).isEqualTo(PriceObservationStatus.UNAVAILABLE);
        assertThat(observed.regularPrice()).isEqualByComparingTo("2.49");
    }

    @Test
    void aZeroPriceIsOkNotAGap() {
        assertThat(prices(new BigDecimal("0"), null, null).status()).isEqualTo(PriceObservationStatus.OK);
    }

    @Test
    void sourceUnitPriceFitsNumeric12Dot4Exactly() {
        assertThat(sourceUnit(new BigDecimal("99999999.9999"), null).sourceUnitPrice())
                .isEqualByComparingTo("99999999.9999");
        assertThatThrownBy(() -> sourceUnit(new BigDecimal("100000000"), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sourceUnitPrice");
    }

    @Test
    void sourceUnitQuantityFitsNumeric10Dot3Exactly() {
        assertThat(sourceUnit(null, new BigDecimal("9999999.999")).sourceUnitQuantity())
                .isEqualByComparingTo("9999999.999");
        assertThatThrownBy(() -> sourceUnit(null, new BigDecimal("10000000")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sourceUnitQuantity");
    }

    @Test
    void twoRecordsWithTheSameValuesAreEqual() {
        PriceObservationDto a = prices(new BigDecimal("1.99"), null, null);
        PriceObservationDto b = prices(new BigDecimal("1.99"), null, null);

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
    }

    @Test
    void textFieldsAreKeptVerbatimWithoutTrimming() {
        PriceObservationDto observed = new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, null, null, " KG ",
                null, null, null, null, null, "  ", null, null, null);

        assertThat(observed.sourceUnit()).isEqualTo(" KG ");
        assertThat(observed.priceReductionReason()).isEqualTo("  ");
    }
}
