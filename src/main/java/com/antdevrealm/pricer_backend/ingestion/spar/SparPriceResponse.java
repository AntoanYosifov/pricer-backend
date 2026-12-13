package com.antdevrealm.pricer_backend.ingestion.spar;

import java.util.Objects;

public record SparPriceResponse(SparPrice price, Integer remainingRequests) {

    public SparPriceResponse {
        Objects.requireNonNull(price, "price");
    }
}
