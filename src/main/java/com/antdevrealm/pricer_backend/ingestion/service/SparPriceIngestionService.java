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
 * any transaction; the RUNNING row, the batch with its outcome, and a failure record each commit on their own.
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

    public SparPriceIngestionService(SparPriceSource source, PriceObservationWriter writer, RetailerRepository retailerRepo,
                           OutletRepository outletRepo, RetailerProductRepository retailerProductRepo,
                           IngestionRunRepository ingestionRunRepo, PlatformTransactionManager transactionManager,
                           HeartbeatClient heartbeat, SparIngestionProperties properties, Clock clock) {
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
        Started started;
        try {
            started = tx.execute(status -> start());
        } catch (Throwable e) {
            heartbeat.failed(null, null, FailureReason.typesOf(e).text());
            throw e;
        }

        RunProgress progress = new RunProgress();
        Outcome outcome;
        try {
            Plan plan = tx.execute(status -> plan(started));
            String stopReason = fetchAll(plan, progress);
            outcome = tx.execute(status -> finish(started.runId(), progress, stopReason));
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

        if (outcome.failure() == null) {
            heartbeat.succeeded(started.runId(), outcome.written());
        } else {
            heartbeat.failed(started.runId(), outcome.written(), outcome.failure());
        }
        return started.runId();
    }

    private Started start() {
        RetailerEntity retailer = retailerRepo.findByCode(RETAILER_CODE)
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' is not seeded"));
        Instant startedAt = clock.instant();
        IngestionRunEntity run = ingestionRunRepo.save(
                new IngestionRunEntity(retailer, IngestionRunKind.PRICE, startedAt));
        return new Started(run.getId(), retailer.getId(), LocalDate.ofInstant(startedAt, clock.getZone()));
    }

    private Plan plan(Started started) {
        OutletEntity outlet = outletRepo.findDefaultOf(started.retailerId())
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' has no default outlet"));
        List<ListingDto> listings = retailerProductRepo.findListingsOf(started.retailerId());
        return new Plan(started.runId(), outlet.getId(), outlet.getExternalCode(), listings, started.observedOn());
    }

    private String fetchAll(Plan plan, RunProgress progress) throws InterruptedException {
        for (ListingDto listing : plan.listings()) {
            if (progress.seen > 0) {
                Thread.sleep(properties.requestDelay());
            }
            progress.seen++;
            fetchOne(plan, listing, progress);

            if (progress.rateLimited) {
                return "stopped after " + progress.seen + " of " + plan.listings().size()
                        + " articles: Spar answered 429 Too Many Requests";
            }
            if (progress.minRemaining != null && progress.minRemaining < properties.remainingRequestsFloor()) {
                return "stopped after " + progress.seen + " of " + plan.listings().size()
                        + " articles: x-remaining-requests " + progress.minRemaining
                        + " is below the floor of " + properties.remainingRequestsFloor();
            }
        }
        return null;
    }

    private void fetchOne(Plan plan, ListingDto listing, RunProgress progress) {
        String articleId = listing.externalId();
        try {
            SparPriceResponse response = source.fetch(articleId, plan.outletCode());
            progress.observeRemaining(response.remainingRequests());
            Instant fetchedAt = clock.instant();
            PriceObservationDto observation = switch (response) {
                case SparPriceResponse.Priced priced -> {
                    progress.warnings += priced.price().warnings().size();
                    yield priced.price().toPriceObservationDto(listing.retailerProductId(), plan.outletId(),
                            plan.observedOn(), fetchedAt, plan.runId());
                }
                case SparPriceResponse.NoPrice noPrice -> PriceObservationDto.unavailable(listing.retailerProductId(),
                        plan.outletId(), plan.observedOn(), fetchedAt, plan.runId());
            };
            progress.observations.add(observation);
        } catch (SparPriceFetchException e) {
            progress.observeRemaining(e.remainingRequests());
            progress.rateLimited = Integer.valueOf(429).equals(e.httpStatus());
            skip(plan, articleId, progress, e);
        } catch (SparPriceParseException e) {
            progress.observeRemaining(e.remainingRequests());
            skip(plan, articleId, progress, e);
        } catch (RuntimeException e) {
            skip(plan, articleId, progress, e);
        }
    }

    private static void skip(Plan plan, String articleId, RunProgress progress, RuntimeException e) {
        progress.failed++;
        log.warn("Spar price run {}: article {} skipped: {}", plan.runId(), articleId, e.getMessage());
    }

    private Outcome finish(UUID runId, RunProgress progress, String stopReason) {
        int written = writer.write(progress.observations);
        IngestionRunEntity run = load(runId, progress);
        RunCounts counts = new RunCounts(progress.seen, written, progress.failed, progress.warnings);
        String failure = stopReason;
        if (failure == null && progress.seen > 0 && written == 0) {
            failure = "no price observation written: " + progress.seen + " seen, " + progress.failed + " failed";
        }
        if (failure == null) {
            run.succeed(clock.instant(), counts);
        } else {
            run.fail(clock.instant(), new FailureReason(failure), counts);
        }
        log.info("Spar price run {} {}: {}, min x-remaining-requests {}", runId, run.getStatus(), counts,
                progress.minRemaining);
        return new Outcome(written, failure);
    }

    private void recordFailure(UUID runId, RunProgress progress, Throwable cause) {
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

    private IngestionRunEntity load(UUID runId, RunProgress progress) {
        IngestionRunEntity run = ingestionRunRepo.findById(runId)
                .orElseThrow(() -> new IllegalStateException("run " + runId + " disappeared"));
        if (progress.minRemaining != null) {
            run.observeRemainingRequests(progress.minRemaining);
        }
        return run;
    }

    private record Started(UUID runId, UUID retailerId, LocalDate observedOn) {
    }

    private record Plan(UUID runId, UUID outletId, String outletCode, List<ListingDto> listings, LocalDate observedOn) {
    }

    /** {@code failure} is null when the run succeeded. */
    private record Outcome(int written, String failure) {
    }

    private static final class RunProgress {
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
