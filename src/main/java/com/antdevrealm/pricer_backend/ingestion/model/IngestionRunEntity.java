package com.antdevrealm.pricer_backend.ingestion.model;

import com.antdevrealm.pricer_backend.catalog.model.RetailerEntity;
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

    @Column(name = "min_remaining_requests")
    private Integer minRemainingRequests;

    @Column
    private String error;

    protected IngestionRunEntity() {
    }

    public IngestionRunEntity(RetailerEntity retailer, IngestionRunKind kind, Instant startedAt) {
        this.retailer = Objects.requireNonNull(retailer, "retailer");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt");
        this.status = IngestionRunStatus.RUNNING;
    }

    public void observeRemainingRequests(int remaining) {
        requireRunning();
        if (minRemainingRequests == null || remaining < minRemainingRequests) {
            minRemainingRequests = remaining;
        }
    }

    public void succeed(Instant finishedAt, int itemsSeen, int itemsWritten) {
        requireRunning();
        Objects.requireNonNull(finishedAt, "finishedAt");
        requireNonNegativeOrNull(itemsSeen, "itemsSeen");
        requireNonNegativeOrNull(itemsWritten, "itemsWritten");

        this.finishedAt = finishedAt;
        this.itemsSeen = itemsSeen;
        this.itemsWritten = itemsWritten;
        this.status = IngestionRunStatus.SUCCESS;
    }

    public void fail(Instant finishedAt, FailureReason reason, Integer itemsSeen, Integer itemsWritten) {
        requireRunning();
        Objects.requireNonNull(finishedAt, "finishedAt");
        Objects.requireNonNull(reason, "reason");
        requireNonNegativeOrNull(itemsSeen, "itemsSeen");
        requireNonNegativeOrNull(itemsWritten, "itemsWritten");

        this.finishedAt = finishedAt;
        this.error = reason.text();
        this.itemsSeen = itemsSeen;
        this.itemsWritten = itemsWritten;
        this.status = IngestionRunStatus.FAILED;
    }

    private void requireRunning() {
        if (status != IngestionRunStatus.RUNNING) {
            throw new IllegalStateException("run " + id + " is already " + status);
        }
    }

    private static void requireNonNegativeOrNull(Integer value, String field) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(field + " must be >= 0, was " + value);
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

    public Integer getMinRemainingRequests() {
        return minRemainingRequests;
    }

    public String getError() {
        return error;
    }
}
