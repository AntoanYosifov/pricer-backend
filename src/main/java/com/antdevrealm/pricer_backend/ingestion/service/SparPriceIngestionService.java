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
    private final SparIngestionProperties properties;
    private final PriceObservationWriter writer;
    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final RetailerProductRepository retailerProductRepo;
    private final IngestionRunRepository ingestionRunRepo;
    private final TransactionTemplate tx;
    private final HeartbeatClient heartbeat;
    private final Clock clock;

    SparPriceIngestionService(SparPriceFetchService fetchService, SparIngestionProperties properties,
                              PriceObservationWriter writer,
                              RetailerRepository retailerRepo, OutletRepository outletRepo,
                              RetailerProductRepository retailerProductRepo,
                              IngestionRunRepository ingestionRunRepo,
                              PlatformTransactionManager transactionManager, HeartbeatClient heartbeat,
                              Clock clock) {
        this.fetchService = fetchService;
        this.properties = properties;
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

        FetchProgress progress = new FetchProgress();
        RunResult result;
        try {
            RunContext context = tx.execute(status -> loadContext(started));
            String stopReason = fetchService.fetchAll(context, progress);
            result = tx.execute(status -> finish(context, progress, stopReason));
        } catch (Throwable e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            recordFailure(started.runId(), progress, e);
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

    private RunResult finish(RunContext context, FetchProgress progress, String stopReason) {
        UUID runId = context.runId();
        int written = writer.write(progress.observations);
        IngestionRunEntity run = load(runId, progress);
        RunCounts counts = new RunCounts(progress.seen, written, progress.failed, progress.warnings);
        String failure = stopReason;
        if (failure == null) {
            failure = PriceCoverage.of(context, progress).shortfall(properties.minPricedPercent());
        }
        // Enough prices were fetched, so zero rows means the write itself went wrong.
        if (failure == null && written == 0) {
            failure = "no price observation written: " + progress.seen + " seen, " + progress.failed + " failed";
        }
        if (failure == null) {
            run.succeed(clock.instant(), counts);
        } else {
            run.fail(clock.instant(), new FailureReason(failure), counts);
        }
        log.info("Spar price run {} {}: {}, min x-remaining-requests {}", runId, run.getStatus(), counts,
                progress.minRemaining);
        return new RunResult(written, failure);
    }

    private void recordFailure(UUID runId, FetchProgress progress, Throwable cause) {
        try {
            tx.executeWithoutResult(status -> load(runId, progress).fail(clock.instant(), FailureReason.of(cause),
                    new RunCounts(progress.seen, null, progress.failed, progress.warnings)));
            log.error("Spar price run {} failed", runId, cause);
        } catch (Throwable recordingFailure) {
            recordingFailure.addSuppressed(cause);
            log.error("Spar price run {} failed and the failure could not be recorded; original cause: {}",
                    runId, cause, recordingFailure);
        }
    }

    private IngestionRunEntity load(UUID runId, FetchProgress progress) {
        IngestionRunEntity run = ingestionRunRepo.findById(runId)
                .orElseThrow(() -> new IllegalStateException("run " + runId + " disappeared"));
        if (progress.minRemaining != null) {
            run.observeRemainingRequests(progress.minRemaining);
        }
        return run;
    }

    private record StartedRun(UUID runId, UUID retailerId, LocalDate observedOn) {
    }

    /** {@code failure} is null when the run succeeded. */
    private record RunResult(int written, String failure) {
    }
}
