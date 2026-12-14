package com.antdevrealm.pricer_backend.ingestion.spar;

import java.util.Objects;

public sealed interface SparPriceResponse {

    Integer remainingRequests();

    record Priced(SparPrice price, Integer remainingRequests) implements SparPriceResponse {

        public Priced {
            Objects.requireNonNull(price, "price");
        }
    }

    record NoPrice(String articleId, Integer remainingRequests) implements SparPriceResponse {

        public NoPrice {
            Objects.requireNonNull(articleId, "articleId");
        }
    }
}
