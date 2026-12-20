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
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceObservationDtoTest {

    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID OUTLET = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 13);
    private static final Instant FETCHED = Instant.parse("2026-12-13T05:00:00Z");

    private static PriceObservationDto withKeys(UUID product, UUID outlet, LocalDate day, Instant fetched, UUID run) {
        return new PriceObservationDto(product, outlet, day, fetched, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private static PriceObservationDto withPrices(BigDecimal price, BigDecimal regular, BigDecimal omnibus) {
        return new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                price, regular, omnibus, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private static PriceObservationDto withSourceUnit(BigDecimal unitPrice, BigDecimal unitQuantity) {
        return new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, unitPrice, unitQuantity, "KG",
                null, null, null, null, null, null, null, null, null);
    }

    @Test
    void statusIsOkWhenThereIsAPrice() {
        assertThat(withPrices(new BigDecimal("0.00"), null, null).status()).isEqualTo(PriceObservationStatus.OK);
    }

    @Test
    void statusIsUnavailableWhenThereIsNoPrice() {
        assertThat(withPrices(null, null, null).status()).isEqualTo(PriceObservationStatus.UNAVAILABLE);
    }

    @Test
    void rejectsEachMissingKeyNamingIt() {
        assertThatNullPointerException().isThrownBy(() -> withKeys(null, OUTLET, DAY, FETCHED, RUN))
                .withMessage("retailerProductId");
        assertThatNullPointerException().isThrownBy(() -> withKeys(PRODUCT, null, DAY, FETCHED, RUN))
                .withMessage("outletId");
        assertThatNullPointerException().isThrownBy(() -> withKeys(PRODUCT, OUTLET, null, FETCHED, RUN))
                .withMessage("observedOn");
        assertThatNullPointerException().isThrownBy(() -> withKeys(PRODUCT, OUTLET, DAY, null, RUN))
                .withMessage("fetchedAt");
        assertThatNullPointerException().isThrownBy(() -> withKeys(PRODUCT, OUTLET, DAY, FETCHED, null))
                .withMessage("ingestionRunId");
    }

    @Test
    void rejectsANegativePriceOfEachKind() {
        BigDecimal negative = new BigDecimal("-0.01");

        assertThatThrownBy(() -> withPrices(negative, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("price");
        assertThatThrownBy(() -> withPrices(null, negative, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("regularPrice");
        assertThatThrownBy(() -> withPrices(null, null, negative))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("omnibusPrice");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.999", "0.001", "100000000.00", "1E10000000"})
    void rejectsAPriceThatDoesNotFitTheMoneyColumn(String value) {
        assertThatThrownBy(() -> withPrices(new BigDecimal(value), null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("numeric(10,2)");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.500", "99999999.99", "0", "1E+2"})
    void acceptsAPriceThatFitsWithoutRounding(String value) {
        BigDecimal price = new BigDecimal(value);

        assertThat(withPrices(price, null, null).price()).isSameAs(price);
    }

    @Test
    void rejectsSourceUnitValuesThatWouldBeRounded() {
        assertThatThrownBy(() -> withSourceUnit(new BigDecimal("7.96001"), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sourceUnitPrice");
        assertThatThrownBy(() -> withSourceUnit(null, new BigDecimal("0.0001")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sourceUnitQuantity");
    }

    @Test
    void acceptsSourceUnitValuesAtTheirColumnScale() {
        PriceObservationDto observed = withSourceUnit(new BigDecimal("7.9600"), new BigDecimal("1.000"));

        assertThat(observed.sourceUnitPrice()).isEqualByComparingTo("7.96");
        assertThat(observed.sourceUnitQuantity()).isEqualByComparingTo("1");
    }

    @Test
    void rejectsANulCharacterInEachTextFieldNamingIt() {
        assertThatThrownBy(() -> new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, null, null, "K\0g",
                null, null, null, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sourceUnit");
        assertThatThrownBy(() -> new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, true, null, "MW\0ST", null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("priceReductionReason");
    }

    @Test
    void acceptsAllOptionalFieldsAsNull() {
        PriceObservationDto observed = withPrices(null, null, null);

        assertThat(observed.sourcePriceDate()).isNull();
        assertThat(observed.onPromotion()).isNull();
        assertThat(observed.appVoucher()).isNull();
    }
}
