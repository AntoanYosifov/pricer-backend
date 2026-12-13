package com.antdevrealm.pricer_backend.ingestion.spar;

import java.util.Objects;

record SparPriceHttpResponse(byte[] body, Integer remainingRequests) {

    SparPriceHttpResponse {
        Objects.requireNonNull(body, "body");
    }
}
