package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;

/** How many of the listings a run was meant to fetch got a real price. "No price" answers are rows, but not prices. */
record PriceCoverage(int expected, int priced, int unavailable, int failed) {

    static PriceCoverage of(RunContext runContext, FetchProgress fetchProgress) {
        int priced = (int) fetchProgress.priceObservationDtos.stream()
                .filter(observation -> observation.status() == PriceObservationStatus.OK)
                .count();
        return new PriceCoverage(runContext.listings().size(), priced,
                fetchProgress.priceObservationDtos.size() - priced, fetchProgress.failed);
    }

    /** Returns why the coverage is too low, or null when it is enough. */
    String shortfall(int minPricedPercent) {
        if (expected == 0) {
            return "no listings to fetch";
        }
        if (priced * 100L >= expected * (long) minPricedPercent) {
            return null;
        }
        return "only " + priced + " of " + expected + " listings priced, below the minimum of " + minPricedPercent
                + "%: " + unavailable + " unavailable, " + failed + " failed";
    }
}
