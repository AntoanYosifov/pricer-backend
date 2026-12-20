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

/** Waits between requests. Never call it inside a transaction: it would hold a database connection for the whole run. */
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

    /**
     * Adds every price and count to {@code progress} as it goes.
     *
     * @return why the loop stopped with listings left, or null when every listing was tried
     */
    String fetchAll(RunContext context, FetchProgress progress) throws InterruptedException {
        for (ListingDto listing : context.listings()) {
            if (progress.seen > 0) {
                Thread.sleep(properties.requestDelay());
            }
            progress.seen++;
            boolean rateLimited = fetchOne(context, listing, progress);

            String limit = limitReached(rateLimited, progress);
            if (limit != null && progress.seen < context.listings().size()) {
                return "stopped after " + progress.seen + " of " + context.listings().size() + " articles: " + limit;
            }
            if (limit != null) {
                log.warn("Spar price run {}: limit reached on the last article: {}", context.runId(), limit);
            }
        }
        return null;
    }

    private String limitReached(boolean rateLimited, FetchProgress progress) {
        if (rateLimited) {
            return "Spar answered 429 Too Many Requests";
        }
        if (progress.minRemaining != null && progress.minRemaining < properties.remainingRequestsFloor()) {
            return "x-remaining-requests " + progress.minRemaining + " is below the floor of "
                    + properties.remainingRequestsFloor();
        }
        return null;
    }

    /** Returns true when Spar answered 429 Too Many Requests. */
    private boolean fetchOne(RunContext context, ListingDto listing, FetchProgress progress) {
        String articleId = listing.externalId();
        try {
            SparPriceResponse response = source.fetch(articleId, context.outletCode());
            progress.observeRemaining(response.remainingRequests());
            Instant fetchedAt = clock.instant();
            PriceObservationDto observation = switch (response) {
                case SparPriceResponse.Priced priced -> {
                    progress.warnings += priced.price().warnings().size();
                    yield priced.price().toPriceObservationDto(listing.retailerProductId(), context.outletId(),
                            context.observedOn(), fetchedAt, context.runId());
                }
                case SparPriceResponse.NoPrice noPrice -> PriceObservationDto.unavailable(listing.retailerProductId(),
                        context.outletId(), context.observedOn(), fetchedAt, context.runId());
            };
            progress.observations.add(observation);
        } catch (SparPriceFetchException e) {
            progress.observeRemaining(e.remainingRequests());
            skip(context, articleId, progress, e);
            return Integer.valueOf(429).equals(e.httpStatus());
        } catch (SparPriceParseException e) {
            progress.observeRemaining(e.remainingRequests());
            skip(context, articleId, progress, e);
        } catch (RuntimeException e) {
            skip(context, articleId, progress, e);
        }
        return false;
    }

    private static void skip(RunContext context, String articleId, FetchProgress progress, RuntimeException e) {
        progress.failed++;
        log.warn("Spar price run {}: article {} skipped: {}", context.runId(), articleId, e.getMessage());
    }
}
