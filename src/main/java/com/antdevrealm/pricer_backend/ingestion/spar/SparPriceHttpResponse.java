package com.antdevrealm.pricer_backend.ingestion.spar;

import java.util.Objects;

record SparPriceHttpResponse(int status, byte[] body, Integer remainingRequests) {

    SparPriceHttpResponse {
        Objects.requireNonNull(body, "body");
    }

    boolean isNotFound() {
        return status == 404;
    }
}
