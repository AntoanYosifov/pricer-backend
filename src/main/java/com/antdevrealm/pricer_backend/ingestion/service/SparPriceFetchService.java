package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceFetchException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceParseException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

@Service
class SparPriceFetchService {

    private static final Logger log = LoggerFactory.getLogger(SparPriceFetchService.class);

    private final SparPriceSource source;
    private final SparIngestionProperties properties;
    private final Clock clock;

    SparPriceFetchService(SparPriceSource source, SparIngestionProperties properties, Clock clock) {
        this.source = source;
        this.properties = properties;
        this.clock = clock;
    }

    /** Returns why it stopped early, or null when every listing was tried. */
    String fetchAll(RunContext context, RunState state) throws InterruptedException {
        for (ListingDto listing : context.listings()) {
            if (state.seen > 0) {
                Thread.sleep(properties.requestDelay());
            }
            state.seen++;
            fetchOne(context, listing, state);

            if (state.rateLimited) {
                return "stopped after " + state.seen + " of " + context.listings().size()
                        + " articles: Spar answered 429 Too Many Requests";
            }
            if (state.minRemaining != null && state.minRemaining < properties.remainingRequestsFloor()) {
                return "stopped after " + state.seen + " of " + context.listings().size()
                        + " articles: x-remaining-requests " + state.minRemaining
                        + " is below the floor of " + properties.remainingRequestsFloor();
            }
        }
        return null;
    }

    private void fetchOne(RunContext context, ListingDto listing, RunState state) {
        String articleId = listing.externalId();
        try {
            SparPriceResponse response = source.fetch(articleId, context.outletCode());
            state.observeRemaining(response.remainingRequests());
            Instant fetchedAt = clock.instant();
            PriceObservationDto observation = switch (response) {
                case SparPriceResponse.Priced priced -> {
                    state.warnings += priced.price().warnings().size();
                    yield priced.price().toPriceObservationDto(listing.retailerProductId(), context.outletId(),
                            context.observedOn(), fetchedAt, context.runId());
                }
                case SparPriceResponse.NoPrice noPrice -> PriceObservationDto.unavailable(listing.retailerProductId(),
                        context.outletId(), context.observedOn(), fetchedAt, context.runId());
            };
            state.observations.add(observation);
        } catch (SparPriceFetchException e) {
            state.observeRemaining(e.remainingRequests());
            state.rateLimited = Integer.valueOf(429).equals(e.httpStatus());
            skip(context, articleId, state, e);
        } catch (SparPriceParseException e) {
            state.observeRemaining(e.remainingRequests());
            skip(context, articleId, state, e);
        } catch (RuntimeException e) {
            skip(context, articleId, state, e);
        }
    }

    private static void skip(RunContext context, String articleId, RunState state, RuntimeException e) {
        state.failed++;
        log.warn("Spar price run {}: article {} skipped: {}", context.runId(), articleId, e.getMessage());
    }
}
