package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;

import java.util.ArrayList;
import java.util.List;

/** What the fetch loop has collected so far. Mutable, so a run that breaks off can still record how far it came. */
final class FetchProgress {

    final List<PriceObservationDto> priceObservationDtos = new ArrayList<>();
    int seen;
    int failed;
    int warnings;
    Integer minRemaining;

    void observeRemaining(Integer remaining) {
        if (remaining != null && (minRemaining == null || remaining < minRemaining)) {
            minRemaining = remaining;
        }
    }
}
