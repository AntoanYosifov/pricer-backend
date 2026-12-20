package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;

import java.util.ArrayList;
import java.util.List;

/** Filled while the run fetches, so a run that breaks off can still record how far it came. */
final class RunState {

    final List<PriceObservationDto> observations = new ArrayList<>();
    int seen;
    int failed;
    int warnings;
    Integer minRemaining;
    boolean rateLimited;

    void observeRemaining(Integer remaining) {
        if (remaining != null && (minRemaining == null || remaining < minRemaining)) {
            minRemaining = remaining;
        }
    }
}
