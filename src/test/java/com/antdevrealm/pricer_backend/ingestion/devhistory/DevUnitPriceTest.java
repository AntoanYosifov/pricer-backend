package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class DevUnitPriceTest {

    @ParameterizedTest
    @CsvSource({"WEIGHT, kg", "VOLUME, l", "PIECE, Stk."})
    void everyUnitTypeGetsThePriceOfOneUnit(UnitType unitType, String unit) {
        DevUnitPrice devUnitPrice = DevUnitPrice.of("product", unitType, new BigDecimal("2.00"));

        assertThat(devUnitPrice.unit()).isEqualTo(unit);
        assertThat(devUnitPrice.quantity()).isEqualByComparingTo("1");
        assertThat(devUnitPrice.price()).isPositive();
    }

    @Test
    void tenEggsShareThePriceOfThePack() {
        assertThat(DevUnitPrice.of("eier", UnitType.PIECE, new BigDecimal("3.32")).price()).isEqualByComparingTo("0.332");
    }

    @Test
    void theProductSoldByWeightHasNone() {
        assertThat(DevUnitPrice.of(DevUnitPrice.WITHOUT_UNIT_PRICE, UnitType.WEIGHT, BigDecimal.ONE))
                .isEqualTo(new DevUnitPrice(null, null, null));
    }
}
