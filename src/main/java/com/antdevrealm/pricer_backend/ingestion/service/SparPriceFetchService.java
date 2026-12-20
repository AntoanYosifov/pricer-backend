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

    private final SparPriceSource sparPriceSource;
    private final SparIngestionProperties sparIngestionProperties;
    private final Clock clock;

    SparPriceFetchService(SparPriceSource sparPriceSource, SparIngestionProperties sparIngestionProperties,
                          Clock clock) {
        this.sparPriceSource = sparPriceSource;
        this.sparIngestionProperties = sparIngestionProperties;
        this.clock = clock;
    }

    /**
     * Adds every price and count to {@code fetchProgress} as it goes.
     *
     * @return why the loop stopped with listings left, or null when every listing was tried
     */
    String fetchAll(RunContext runContext, FetchProgress fetchProgress) throws InterruptedException {
        for (ListingDto listingDto : runContext.listings()) {
            if (fetchProgress.seen > 0) {
                Thread.sleep(sparIngestionProperties.requestDelay());
            }
            fetchProgress.seen++;
            boolean rateLimited = fetchOne(runContext, listingDto, fetchProgress);

            String limit = limitReached(rateLimited, fetchProgress);
            if (limit != null && fetchProgress.seen < runContext.listings().size()) {
                return "stopped after " + fetchProgress.seen + " of " + runContext.listings().size() + " articles: "
                        + limit;
            }
            if (limit != null) {
                log.warn("Spar price run {}: limit reached on the last article: {}", runContext.runId(), limit);
            }
        }
        return null;
    }

    private String limitReached(boolean rateLimited, FetchProgress fetchProgress) {
        if (rateLimited) {
            return "Spar answered 429 Too Many Requests";
        }
        if (fetchProgress.minRemaining != null
                && fetchProgress.minRemaining < sparIngestionProperties.remainingRequestsFloor()) {
            return "x-remaining-requests " + fetchProgress.minRemaining + " is below the floor of "
                    + sparIngestionProperties.remainingRequestsFloor();
        }
        return null;
    }

    /** Returns true when Spar answered 429 Too Many Requests. */
    private boolean fetchOne(RunContext runContext, ListingDto listingDto, FetchProgress fetchProgress) {
        String articleId = listingDto.externalId();
        try {
            SparPriceResponse sparPriceResponse = sparPriceSource.fetch(articleId, runContext.outletCode());
            fetchProgress.observeRemaining(sparPriceResponse.remainingRequests());
            Instant fetchedAt = clock.instant();
            PriceObservationDto priceObservationDto = switch (sparPriceResponse) {
                case SparPriceResponse.Priced sparPriceResponsePriced -> {
                    fetchProgress.warnings += sparPriceResponsePriced.price().warnings().size();
                    yield sparPriceResponsePriced.price().toPriceObservationDto(listingDto.retailerProductId(),
                            runContext.outletId(), runContext.observedOn(), fetchedAt, runContext.runId());
                }
                case SparPriceResponse.NoPrice sparPriceResponseNoPrice ->
                        PriceObservationDto.unavailable(listingDto.retailerProductId(), runContext.outletId(),
                                runContext.observedOn(), fetchedAt, runContext.runId());
            };
            fetchProgress.priceObservationDtos.add(priceObservationDto);
        } catch (SparPriceFetchException e) {
            fetchProgress.observeRemaining(e.remainingRequests());
            skip(runContext, articleId, fetchProgress, e);
            return Integer.valueOf(429).equals(e.httpStatus());
        } catch (SparPriceParseException e) {
            fetchProgress.observeRemaining(e.remainingRequests());
            skip(runContext, articleId, fetchProgress, e);
        } catch (RuntimeException e) {
            skip(runContext, articleId, fetchProgress, e);
        }
        return false;
    }

    private static void skip(RunContext runContext, String articleId, FetchProgress fetchProgress, RuntimeException e) {
        fetchProgress.failed++;
        log.warn("Spar price run {}: article {} skipped: {}", runContext.runId(), articleId, e.getMessage());
    }
}
