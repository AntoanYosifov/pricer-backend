package com.antdevrealm.pricer_backend.ingestion.spar.dto;

import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SparPriceDtoTest {

    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID OUTLET = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 13);
    private static final Instant FETCHED = Instant.parse("2026-12-13T05:00:00Z");

    private static PriceObservationDto map(SparPriceDto price) {
        return price.toPriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN);
    }

    @Test
    void copiesTheKeysAndEveryValueFieldUnchanged() {
        BigDecimal price = new BigDecimal("1.99");
        BigDecimal regular = new BigDecimal("2.49");
        BigDecimal omnibus = new BigDecimal("1.89");
        BigDecimal unitPrice = new BigDecimal("7.9600");
        BigDecimal unitQuantity = new BigDecimal("1.000");
        SparPriceDto spar = new SparPriceDto("2020004166917", price, regular, omnibus, unitPrice, unitQuantity, "KG",
                DAY.minusDays(1), true, true, true, true, DAY.minusDays(10), "DAUERHAFT", true, true, true,
                List.of("a warning"));

        PriceObservationDto observed = map(spar);

        assertThat(observed.retailerProductId()).isEqualTo(PRODUCT);
        assertThat(observed.outletId()).isEqualTo(OUTLET);
        assertThat(observed.observedOn()).isEqualTo(DAY);
        assertThat(observed.fetchedAt()).isEqualTo(FETCHED);
        assertThat(observed.ingestionRunId()).isEqualTo(RUN);
        assertThat(observed.sourcePriceDate()).isEqualTo(DAY.minusDays(1));
        assertThat(observed.price()).isSameAs(price);
        assertThat(observed.regularPrice()).isSameAs(regular);
        assertThat(observed.omnibusPrice()).isSameAs(omnibus);
        assertThat(observed.sourceUnitPrice()).isSameAs(unitPrice);
        assertThat(observed.sourceUnitQuantity()).isSameAs(unitQuantity);
        assertThat(observed.sourceUnit()).isEqualTo("KG");
        assertThat(observed.priceReducedSince()).isEqualTo(DAY.minusDays(10));
        assertThat(observed.priceReductionReason()).isEqualTo("DAUERHAFT");
    }

    @Test
    void copiesNullAsNull() {
        SparPriceDto spar = new SparPriceDto("2020004166917", new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, List.of());

        PriceObservationDto observed = map(spar);

        assertThat(observed).isEqualTo(new PriceObservationDto(PRODUCT, OUTLET, DAY, FETCHED, RUN, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null));
    }

    // One flag TRUE at a time: two flags swapped in the mapping would show up here,
    // not in a test where they all carry the same value.
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void eachPromoFlagLandsInItsOwnField(int index) {
        Boolean[] flags = new Boolean[7];
        flags[index] = true;
        SparPriceDto spar = new SparPriceDto("2020004166917", new BigDecimal("1.99"), null, null, null, null, null,
                null, flags[0], flags[1], flags[2], flags[3], null, null, flags[4], flags[5], flags[6], List.of());

        PriceObservationDto o = map(spar);

        List<Boolean> mapped = new ArrayList<>(Arrays.asList(o.onPromotion(), o.hasPromotionPrice(),
                o.everydayLowPrice(), o.priceReduced(), o.multibuyDiscount(), o.percentageDiscount(), o.appVoucher()));
        assertThat(mapped).containsExactly(flags);
    }

    @Test
    void falseStaysFalseAndIsNotConfusedWithNull() {
        SparPriceDto spar = new SparPriceDto("2020004166917", new BigDecimal("1.99"), null, null, null, null, null,
                null, false, false, false, false, null, null, false, false, false, List.of());

        PriceObservationDto o = map(spar);

        assertThat(List.of(o.onPromotion(), o.hasPromotionPrice(), o.everydayLowPrice(), o.priceReduced(),
                o.multibuyDiscount(), o.percentageDiscount(), o.appVoucher())).containsOnly(false);
    }
}
