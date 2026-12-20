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
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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

    private final SparPriceFetchService fetchService;
    private final PriceObservationWriter writer;
    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final RetailerProductRepository retailerProductRepo;
    private final IngestionRunRepository ingestionRunRepo;
    private final TransactionTemplate tx;
    private final HeartbeatClient heartbeat;
    private final Clock clock;

    public SparPriceIngestionService(SparPriceFetchService fetchService, PriceObservationWriter writer,
                                     RetailerRepository retailerRepo, OutletRepository outletRepo,
                                     RetailerProductRepository retailerProductRepo,
                                     IngestionRunRepository ingestionRunRepo,
                                     PlatformTransactionManager transactionManager, HeartbeatClient heartbeat,
                                     Clock clock) {
        this.fetchService = fetchService;
        this.writer = writer;
        this.retailerRepo = retailerRepo;
        this.outletRepo = outletRepo;
        this.retailerProductRepo = retailerProductRepo;
        this.ingestionRunRepo = ingestionRunRepo;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.heartbeat = heartbeat;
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
            String stopReason = fetchService.fetchAll(context, state);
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

    /** {@code failure} is null when the run succeeded. */
    private record RunResult(int written, String failure) {
    }
}
