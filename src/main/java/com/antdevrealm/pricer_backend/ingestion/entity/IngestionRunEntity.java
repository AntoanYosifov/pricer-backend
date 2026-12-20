package com.antdevrealm.pricer_backend.ingestion.entity;

import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunKind;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunStatus;
import com.antdevrealm.pricer_backend.ingestion.value.FailureReason;
import com.antdevrealm.pricer_backend.ingestion.value.RunCounts;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "ingestion_run")
public class IngestionRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "retailer_id", nullable = false, updatable = false)
    private RetailerEntity retailer;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private IngestionRunKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private IngestionRunStatus status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "items_seen")
    private Integer itemsSeen;

    @Column(name = "items_written")
    private Integer itemsWritten;

    @Column(name = "items_failed")
    private Integer itemsFailed;

    @Column
    private Integer warnings;

    @Column(name = "min_remaining_requests")
    private Integer minRemainingRequests;

    @Column
    private String error;

    protected IngestionRunEntity() {
    }

    public IngestionRunEntity(RetailerEntity retailerEntity, IngestionRunKind ingestionRunKind, Instant startedAt) {
        this.retailer = Objects.requireNonNull(retailerEntity, "retailer");
        this.kind = Objects.requireNonNull(ingestionRunKind, "kind");
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt");
        this.status = IngestionRunStatus.RUNNING;
    }

    public void observeRemainingRequests(int remaining) {
        requireRunning();
        if (minRemainingRequests == null || remaining < minRemainingRequests) {
            minRemainingRequests = remaining;
        }
    }

    public void succeed(Instant finishedAt, RunCounts runCounts) {
        requireRunning();
        Objects.requireNonNull(finishedAt, "finishedAt");
        Objects.requireNonNull(runCounts, "counts");
        if (!runCounts.isComplete()) {
            throw new IllegalArgumentException("a successful run knows all its counts, was " + runCounts);
        }

        this.finishedAt = finishedAt;
        assign(runCounts);
        this.status = IngestionRunStatus.SUCCESS;
    }

    public void fail(Instant finishedAt, FailureReason failureReason, RunCounts runCounts) {
        requireRunning();
        Objects.requireNonNull(finishedAt, "finishedAt");
        Objects.requireNonNull(failureReason, "reason");
        Objects.requireNonNull(runCounts, "counts");

        this.finishedAt = finishedAt;
        this.error = failureReason.text();
        assign(runCounts);
        this.status = IngestionRunStatus.FAILED;
    }

    private void assign(RunCounts runCounts) {
        this.itemsSeen = runCounts.seen();
        this.itemsWritten = runCounts.written();
        this.itemsFailed = runCounts.failed();
        this.warnings = runCounts.warnings();
    }

    private void requireRunning() {
        if (status != IngestionRunStatus.RUNNING) {
            throw new IllegalStateException("run " + id + " is already " + status);
        }
    }

    public UUID getId() {
        return id;
    }

    public RetailerEntity getRetailer() {
        return retailer;
    }

    public IngestionRunKind getKind() {
        return kind;
    }

    public IngestionRunStatus getStatus() {
        return status;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Integer getItemsSeen() {
        return itemsSeen;
    }

    public Integer getItemsWritten() {
        return itemsWritten;
    }

    public Integer getItemsFailed() {
        return itemsFailed;
    }

    public Integer getWarnings() {
        return warnings;
    }

    public Integer getMinRemainingRequests() {
        return minRemainingRequests;
    }

    public String getError() {
        return error;
    }
}
