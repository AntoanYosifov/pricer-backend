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

    private final SparPriceFetchService sparPriceFetchService;
    private final SparIngestionProperties sparIngestionProperties;
    private final PriceObservationWriter priceObservationWriter;
    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final RetailerProductRepository retailerProductRepo;
    private final IngestionRunRepository ingestionRunRepo;
    private final TransactionTemplate newTransaction;
    private final HeartbeatClient heartbeatClient;
    private final Clock clock;

    SparPriceIngestionService(SparPriceFetchService sparPriceFetchService,
                              SparIngestionProperties sparIngestionProperties,
                              PriceObservationWriter priceObservationWriter,
                              RetailerRepository retailerRepo, OutletRepository outletRepo,
                              RetailerProductRepository retailerProductRepo,
                              IngestionRunRepository ingestionRunRepo,
                              PlatformTransactionManager transactionManager, HeartbeatClient heartbeatClient,
                              Clock clock) {
        this.sparPriceFetchService = sparPriceFetchService;
        this.sparIngestionProperties = sparIngestionProperties;
        this.priceObservationWriter = priceObservationWriter;
        this.retailerRepo = retailerRepo;
        this.outletRepo = outletRepo;
        this.retailerProductRepo = retailerProductRepo;
        this.ingestionRunRepo = ingestionRunRepo;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.heartbeatClient = heartbeatClient;
        this.clock = clock;
    }

    public UUID run() {
        heartbeatClient.started();
        StartedRun startedRun;
        try {
            startedRun = newTransaction.execute(status -> start());
        } catch (Throwable e) {
            heartbeatClient.failed(null, null, FailureReason.typesOf(e).text());
            throw e;
        }

        FetchProgress fetchProgress = new FetchProgress();
        RunResult runResult;
        try {
            RunContext runContext = newTransaction.execute(status -> loadContext(startedRun));
            String stopReason = sparPriceFetchService.fetchAll(runContext, fetchProgress);
            runResult = newTransaction.execute(status -> finish(runContext, fetchProgress, stopReason));
        } catch (Throwable e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            recordFailure(startedRun.runId(), fetchProgress, e);
            // Types only: a database error's message can quote the rejected row, prices included.
            heartbeatClient.failed(startedRun.runId(), null, FailureReason.typesOf(e).text());
            if (e instanceof Error error) {
                throw error;
            }
            return startedRun.runId();
        }

        if (runResult.failure() == null) {
            heartbeatClient.succeeded(startedRun.runId(), runResult.written());
        } else {
            heartbeatClient.failed(startedRun.runId(), runResult.written(), runResult.failure());
        }
        return startedRun.runId();
    }

    private StartedRun start() {
        RetailerEntity retailerEntity = retailerRepo.findByCode(RETAILER_CODE)
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' is not seeded"));
        Instant startedAt = clock.instant();
        IngestionRunEntity ingestionRunEntity = ingestionRunRepo.save(
                new IngestionRunEntity(retailerEntity, IngestionRunKind.PRICE, startedAt));
        return new StartedRun(ingestionRunEntity.getId(), retailerEntity.getId(),
                LocalDate.ofInstant(startedAt, clock.getZone()));
    }

    private RunContext loadContext(StartedRun startedRun) {
        OutletEntity outletEntity = outletRepo.findDefaultOf(startedRun.retailerId())
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' has no default outlet"));
        List<ListingDto> listingDtos = retailerProductRepo.findListingsOf(startedRun.retailerId());
        return new RunContext(startedRun.runId(), outletEntity.getId(), outletEntity.getExternalCode(), listingDtos,
                startedRun.observedOn());
    }

    private RunResult finish(RunContext runContext, FetchProgress fetchProgress, String stopReason) {
        UUID runId = runContext.runId();
        int written = priceObservationWriter.write(fetchProgress.priceObservationDtos);
        IngestionRunEntity ingestionRunEntity = load(runId, fetchProgress);
        RunCounts runCounts = new RunCounts(fetchProgress.seen, written, fetchProgress.failed, fetchProgress.warnings);
        String failure = stopReason;
        if (failure == null) {
            failure = PriceCoverage.of(runContext, fetchProgress).shortfall(sparIngestionProperties.minPricedPercent());
        }
        // Enough prices were fetched, so zero rows means the write itself went wrong.
        if (failure == null && written == 0) {
            failure = "no price observation written: " + fetchProgress.seen + " seen, " + fetchProgress.failed
                    + " failed";
        }
        if (failure == null) {
            ingestionRunEntity.succeed(clock.instant(), runCounts);
        } else {
            ingestionRunEntity.fail(clock.instant(), new FailureReason(failure), runCounts);
        }
        log.info("Spar price run {} {}: {}, min x-remaining-requests {}", runId, ingestionRunEntity.getStatus(),
                runCounts, fetchProgress.minRemaining);
        return new RunResult(written, failure);
    }

    private void recordFailure(UUID runId, FetchProgress fetchProgress, Throwable cause) {
        try {
            newTransaction.executeWithoutResult(status -> load(runId, fetchProgress).fail(clock.instant(),
                    FailureReason.of(cause),
                    new RunCounts(fetchProgress.seen, null, fetchProgress.failed, fetchProgress.warnings)));
            log.error("Spar price run {} failed", runId, cause);
        } catch (Throwable recordingFailure) {
            recordingFailure.addSuppressed(cause);
            log.error("Spar price run {} failed and the failure could not be recorded; original cause: {}",
                    runId, cause, recordingFailure);
        }
    }

    private IngestionRunEntity load(UUID runId, FetchProgress fetchProgress) {
        IngestionRunEntity ingestionRunEntity = ingestionRunRepo.findById(runId)
                .orElseThrow(() -> new IllegalStateException("run " + runId + " disappeared"));
        if (fetchProgress.minRemaining != null) {
            ingestionRunEntity.observeRemainingRequests(fetchProgress.minRemaining);
        }
        return ingestionRunEntity;
    }

    private record StartedRun(UUID runId, UUID retailerId, LocalDate observedOn) {
    }

    /** {@code failure} is null when the run succeeded. */
    private record RunResult(int written, String failure) {
    }
}
