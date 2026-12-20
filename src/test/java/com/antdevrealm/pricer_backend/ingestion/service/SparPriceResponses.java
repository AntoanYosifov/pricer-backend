package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;

import java.math.BigDecimal;
import java.util.List;

/** Answers of a mocked {@code SparPriceSource}. */
final class SparPriceResponses {

    private SparPriceResponses() {
    }

    static SparPriceResponse priced(String price, Integer remaining, String... warnings) {
        BigDecimal amount = new BigDecimal(price);
        return new SparPriceResponse.Priced(new SparPriceDto("x", amount, amount, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, List.of(warnings)), remaining);
    }
}
