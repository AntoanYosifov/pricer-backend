package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.catalog.entity.OutletEntity;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
import com.antdevrealm.pricer_backend.ingestion.value.FailureReason;
import com.antdevrealm.pricer_backend.ingestion.entity.IngestionRunEntity;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunKind;
import com.antdevrealm.pricer_backend.ingestion.value.RunCounts;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceFetchException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceParseException;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The only caller of {@link IngestionRunEntity#succeed} and {@link IngestionRunEntity#fail}. Fetches run outside
 * any transaction; the RUNNING row, the batch with its result, and a failure record each commit on their own.
 */
@Service
public class SparPriceIngestionService {

    static final String RETAILER_CODE = "spar";

    private static final Logger log = LoggerFactory.getLogger(SparPriceIngestionService.class);

    private final SparPriceSource source;
    private final PriceObservationWriter writer;
    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final RetailerProductRepository retailerProductRepo;
    private final IngestionRunRepository ingestionRunRepo;
    private final TransactionTemplate tx;
    private final HeartbeatClient heartbeat;
    private final SparIngestionProperties properties;
    private final Clock clock;

    public SparPriceIngestionService(SparPriceSource source, PriceObservationWriter writer,
                                     RetailerRepository retailerRepo, OutletRepository outletRepo,
                                     RetailerProductRepository retailerProductRepo,
                                     IngestionRunRepository ingestionRunRepo,
                                     PlatformTransactionManager transactionManager, HeartbeatClient heartbeat,
                                     SparIngestionProperties properties, Clock clock) {
        this.source = source;
        this.writer = writer;
        this.retailerRepo = retailerRepo;
        this.outletRepo = outletRepo;
        this.retailerProductRepo = retailerProductRepo;
        this.ingestionRunRepo = ingestionRunRepo;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.heartbeat = heartbeat;
        this.properties = properties;
        this.clock = clock;
    }

    public UUID run() {
        heartbeat.started();
        StartedRun started;
        try {
            started = tx.execute(status -> start());
        } catch (Throwable e) {
            heartbeat.failed(null, null, FailureReason.typesOf(e).text());
            throw e;
        }

        RunState state = new RunState();
        RunResult result;
        try {
            RunContext context = tx.execute(status -> loadContext(started));
            String stopReason = fetchAll(context, state);
            result = tx.execute(status -> finish(started.runId(), state, stopReason));
        } catch (Throwable e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            recordFailure(started.runId(), state, e);
            // Types only: a database error's message can quote the rejected row, prices included.
            heartbeat.failed(started.runId(), null, FailureReason.typesOf(e).text());
            if (e instanceof Error error) {
                throw error;
            }
            return started.runId();
        }

        if (result.failure() == null) {
            heartbeat.succeeded(started.runId(), result.written());
        } else {
            heartbeat.failed(started.runId(), result.written(), result.failure());
        }
        return started.runId();
    }

    private StartedRun start() {
        RetailerEntity retailer = retailerRepo.findByCode(RETAILER_CODE)
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' is not seeded"));
        Instant startedAt = clock.instant();
        IngestionRunEntity run = ingestionRunRepo.save(
                new IngestionRunEntity(retailer, IngestionRunKind.PRICE, startedAt));
        return new StartedRun(run.getId(), retailer.getId(), LocalDate.ofInstant(startedAt, clock.getZone()));
    }

    private RunContext loadContext(StartedRun started) {
        OutletEntity outlet = outletRepo.findDefaultOf(started.retailerId())
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' has no default outlet"));
        List<ListingDto> listings = retailerProductRepo.findListingsOf(started.retailerId());
        return new RunContext(started.runId(), outlet.getId(), outlet.getExternalCode(), listings,
                started.observedOn());
    }

    private String fetchAll(RunContext context, RunState state) throws InterruptedException {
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

    private RunResult finish(UUID runId, RunState state, String stopReason) {
        int written = writer.write(state.observations);
        IngestionRunEntity run = load(runId, state);
        RunCounts counts = new RunCounts(state.seen, written, state.failed, state.warnings);
        String failure = stopReason;
        if (failure == null && state.seen > 0 && written == 0) {
            failure = "no price observation written: " + state.seen + " seen, " + state.failed + " failed";
        }
        if (failure == null) {
            run.succeed(clock.instant(), counts);
        } else {
            run.fail(clock.instant(), new FailureReason(failure), counts);
        }
        log.info("Spar price run {} {}: {}, min x-remaining-requests {}", runId, run.getStatus(), counts,
                state.minRemaining);
        return new RunResult(written, failure);
    }

    private void recordFailure(UUID runId, RunState state, Throwable cause) {
        try {
            tx.executeWithoutResult(status -> load(runId, state).fail(clock.instant(), FailureReason.of(cause),
                    new RunCounts(state.seen, null, state.failed, state.warnings)));
            log.error("Spar price run {} failed", runId, cause);
        } catch (Throwable recordingFailure) {
            recordingFailure.addSuppressed(cause);
            log.error("Spar price run {} failed and the failure could not be recorded; original cause: {}",
                    runId, cause, recordingFailure);
        }
    }

    private IngestionRunEntity load(UUID runId, RunState state) {
        IngestionRunEntity run = ingestionRunRepo.findById(runId)
                .orElseThrow(() -> new IllegalStateException("run " + runId + " disappeared"));
        if (state.minRemaining != null) {
            run.observeRemainingRequests(state.minRemaining);
        }
        return run;
    }

    private record StartedRun(UUID runId, UUID retailerId, LocalDate observedOn) {
    }

    private record RunContext(UUID runId, UUID outletId, String outletCode, List<ListingDto> listings,
                              LocalDate observedOn) {
    }

    /** {@code failure} is null when the run succeeded. */
    private record RunResult(int written, String failure) {
    }

    private static final class RunState {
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
}
