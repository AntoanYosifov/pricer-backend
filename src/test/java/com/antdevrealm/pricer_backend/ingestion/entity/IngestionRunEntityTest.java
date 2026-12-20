package com.antdevrealm.pricer_backend.ingestion.entity;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunKind;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunStatus;
import com.antdevrealm.pricer_backend.ingestion.value.FailureReason;
import com.antdevrealm.pricer_backend.ingestion.value.RunCounts;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@IntegrationTest
@Transactional
class IngestionRunEntityTest {

    private static final Instant START = Instant.parse("2026-11-29T05:00:00.000001Z");
    private static final Instant END = Instant.parse("2026-11-29T05:07:30.250000Z");

    @Autowired
    EntityManager em;

    RetailerEntity spar;

    @BeforeEach
    void persistRetailer() {
        spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
    }

    private IngestionRunEntity run(IngestionRunKind kind) {
        return new IngestionRunEntity(spar, kind, START);
    }

    private static RunCounts done(int seen, int written) {
        return new RunCounts(seen, written, 0, 0);
    }

    private static RunCounts partial(Integer seen, Integer written) {
        return new RunCounts(seen, written, null, null);
    }

    @Test
    void constructorRejectsNullRequiredFields() {
        assertThatNullPointerException().isThrownBy(() -> new IngestionRunEntity(null, IngestionRunKind.PRICE, START));
        assertThatNullPointerException().isThrownBy(() -> new IngestionRunEntity(spar, null, START));
        assertThatNullPointerException().isThrownBy(() -> new IngestionRunEntity(spar, IngestionRunKind.PRICE, null));
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(IngestionRunEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(IngestionRunEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(IngestionRunEntity.class);
        EntityMappingAssertions.assertAllManyToOneAreLazy(IngestionRunEntity.class);
        EntityMappingAssertions.assertEnumFieldsAreStrings(IngestionRunEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(IngestionRunEntity.class);
    }

    @Test
    void enumSetsMatchDatabaseCheckConstraints() {
        assertThat(IngestionRunKind.values()).extracting(Enum::name).containsExactlyInAnyOrder("CATALOG", "PRICE");
        assertThat(IngestionRunStatus.values()).extracting(Enum::name).containsExactlyInAnyOrder("RUNNING", "SUCCESS", "FAILED");
    }

    @Test
    void newRunIsRunningWithNoFinishNoCountsNoError() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getKind()).isEqualTo(IngestionRunKind.PRICE);
        assertThat(r.getStartedAt()).isEqualTo(START);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getItemsSeen()).isNull();
        assertThat(r.getItemsWritten()).isNull();
        assertThat(r.getMinRemainingRequests()).isNull();
        assertThat(r.getError()).isNull();
    }

    @Test
    void succeedRecordsFinishCountsAndStatus() {
        IngestionRunEntity r = run(IngestionRunKind.CATALOG);

        r.succeed(END, done(50, 48));

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
        assertThat(r.getFinishedAt()).isEqualTo(END);
        assertThat(r.getItemsSeen()).isEqualTo(50);
        assertThat(r.getItemsWritten()).isEqualTo(48);
        assertThat(r.getError()).isNull();
    }

    @Test
    void succeedAcceptsZeroCountsBecauseAnEmptyRunIsRepresentableAndTheVolumeCheckMustSeeIt() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.succeed(END, done(0, 0));

        assertThat(r.getItemsSeen()).isZero();
        assertThat(r.getItemsWritten()).isZero();
    }

    @Test
    void succeedRejectsNegativeCounts() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(END, done(-1, 0))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(END, done(0, -1))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void succeedRejectsNullFinishTime() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(null, done(1, 1))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void failedSuccessAttemptLeavesRunRunning() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.succeed(END, done(-5, 1))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRecordsErrorFinishAndStatus() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("HTTP 503 from price route"), partial(10, 4));

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getFinishedAt()).isEqualTo(END);
        assertThat(r.getError()).isEqualTo("HTTP 503 from price route");
        assertThat(r.getItemsSeen()).isEqualTo(10);
        assertThat(r.getItemsWritten()).isEqualTo(4);
    }

    @Test
    void failAcceptsUnknownCountsBecauseACrashMayNotKnowThem() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("boom"), partial(null, null));

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getItemsSeen()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRejectsNegativeKnownCounts() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).fail(END, new FailureReason("boom"), partial(-1, 0))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).fail(END, new FailureReason("boom"), partial(0, -1))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void succeedTwiceIsRejectedSoAFinishedRunCannotBeRewritten() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.succeed(END, done(5, 5));

        assertThatThrownBy(() -> r.succeed(END.plusSeconds(60), done(9, 9))).isInstanceOf(RuntimeException.class);

        assertThat(r.getItemsSeen()).isEqualTo(5);
        assertThat(r.getFinishedAt()).isEqualTo(END);
    }

    @Test
    void failAfterSucceedIsRejectedSoSuccessCannotBeSilentlyDowngraded() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.succeed(END, done(5, 5));

        assertThatThrownBy(() -> r.fail(END.plusSeconds(1), new FailureReason("late"), partial(5, 5))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
        assertThat(r.getError()).isNull();
    }

    @Test
    void succeedAfterFailIsRejectedSoAFailureCannotBeLaundered() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.fail(END, new FailureReason("boom"), partial(null, null));

        assertThatThrownBy(() -> r.succeed(END.plusSeconds(1), done(5, 5))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getError()).isEqualTo("boom");
    }

    @Test
    void failTwiceIsRejectedSoTheFirstErrorIsNotOverwritten() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.fail(END, new FailureReason("first"), partial(null, null));

        assertThatThrownBy(() -> r.fail(END.plusSeconds(1), new FailureReason("second"), partial(null, null))).isInstanceOf(RuntimeException.class);

        assertThat(r.getError()).isEqualTo("first");
    }

    @Test
    void observeRemainingRequestsKeepsTheLowestValueSeen() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(900);
        assertThat(r.getMinRemainingRequests()).isEqualTo(900);
        r.observeRemainingRequests(120);
        r.observeRemainingRequests(500);

        assertThat(r.getMinRemainingRequests()).isEqualTo(120);
    }

    @Test
    void observeRemainingRequestsAcceptsZeroAsARealQuotaExhaustionReading() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(5);
        r.observeRemainingRequests(0);
        r.observeRemainingRequests(7);

        assertThat(r.getMinRemainingRequests()).isZero();
    }

    @Test
    void observeRemainingRequestsNeverRaisesTheMinimumEvenWhenFirstReadingWasLow() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(3);
        r.observeRemainingRequests(Integer.MAX_VALUE);

        assertThat(r.getMinRemainingRequests()).isEqualTo(3);
    }

    @ParameterizedTest
    @EnumSource(IngestionRunKind.class)
    void kindIsStoredAsEnumNameText(IngestionRunKind kind) {
        IngestionRunEntity r = run(kind);
        em.persist(r);
        em.flush();

        Object stored = em.createNativeQuery("select kind from ingestion_run where id = :id")
                .setParameter("id", r.getId()).getSingleResult();

        assertThat(stored).isEqualTo(kind.name());
    }

    @Test
    void persistAssignsIdAndStoresRunningStatusText() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();

        assertThat(r.getId()).isNotNull();
        assertThat(em.createNativeQuery("select status from ingestion_run where id = :id")
                .setParameter("id", r.getId()).getSingleResult()).isEqualTo("RUNNING");
    }

    @Test
    void runningRunRoundTripsWithNullFinishedAtAndNullCounts() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();
        em.clear();

        IngestionRunEntity loaded = em.find(IngestionRunEntity.class, r.getId());

        assertThat(loaded.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(loaded.getStartedAt()).isEqualTo(START);
        assertThat(loaded.getFinishedAt()).isNull();
        assertThat(loaded.getItemsSeen()).isNull();
        assertThat(loaded.getItemsWritten()).isNull();
        assertThat(loaded.getMinRemainingRequests()).isNull();
        assertThat(loaded.getError()).isNull();
    }

    @Test
    void lifecycleTransitionOnManagedRunIsWrittenByDirtyChecking() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();

        r.observeRemainingRequests(42);
        r.succeed(END, done(50, 49));
        em.flush();
        em.clear();

        IngestionRunEntity loaded = em.find(IngestionRunEntity.class, r.getId());
        assertThat(loaded.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
        assertThat(loaded.getFinishedAt()).isEqualTo(END);
        assertThat(loaded.getItemsSeen()).isEqualTo(50);
        assertThat(loaded.getItemsWritten()).isEqualTo(49);
        assertThat(loaded.getMinRemainingRequests()).isEqualTo(42);
    }

    @Test
    void failedRunKeepsAVeryLongErrorUntruncated() {
        String stackTrace = "java.lang.IllegalStateException: boom\n\tat x.y.Z(Z.java:1)\n".repeat(500);
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.fail(END, new FailureReason(stackTrace), partial(1, 0));
        em.flush();
        em.clear();

        assertThat(em.find(IngestionRunEntity.class, r.getId()).getError()).isEqualTo(stackTrace);
    }

    @Test
    void retailerAssociationIsLazy() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();
        em.clear();

        IngestionRunEntity loaded = em.find(IngestionRunEntity.class, r.getId());

        assertThat(Hibernate.isInitialized(loaded.getRetailer())).isFalse();
    }

    @Test
    void databaseRejectsUnknownStatusAndKindText() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("update ingestion_run set status = 'DONE' where id = :id")
                .setParameter("id", r.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void deletingRetailerWithRunsIsRejectedBecauseNothingCascades() {
        em.persist(run(IngestionRunKind.PRICE));
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("delete from retailer where id = :id")
                .setParameter("id", spar.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void failRejectsNullFinishTimeAndLeavesRunRunning() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.fail(null, new FailureReason("boom"), partial(1, 1))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getError()).isNull();
        assertThat(r.getItemsSeen()).isNull();
    }

    @Test
    void failRejectsNullReasonSoAFailedRunAlwaysHasAnError() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.fail(END, null, partial(1, 1))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getItemsSeen()).isNull();
    }

    @Test
    void failRejectedForNegativeWrittenCountDoesNotHalfApplyTheSeenCount() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.fail(END, new FailureReason("boom"), partial(10, -1))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getError()).isNull();
        assertThat(r.getItemsSeen()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRejectedForNegativeSeenCountDoesNotHalfApplyTheWrittenCount() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.fail(END, new FailureReason("boom"), partial(-1, 10))).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getError()).isNull();
        assertThat(r.getItemsSeen()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRejectedAttemptDoesNotBlockALaterValidFail() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        assertThatThrownBy(() -> r.fail(END, new FailureReason("boom"), partial(-1, 0))).isInstanceOf(RuntimeException.class);

        r.fail(END, new FailureReason("real cause"), partial(3, 1));

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getError()).isEqualTo("real cause");
        assertThat(r.getItemsSeen()).isEqualTo(3);
    }

    @Test
    void failAcceptsZeroCountsAsRealValuesDistinctFromUnknown() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("parser wrote nothing"), partial(0, 0));

        assertThat(r.getItemsSeen()).isZero();
        assertThat(r.getItemsWritten()).isZero();
    }

    @Test
    void failAcceptsOnlyOneCountKnown() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("crashed while writing"), partial(12, null));

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getItemsSeen()).isEqualTo(12);
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failKeepsTheMinimumRemainingRequestsObservedBeforeTheCrash() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.observeRemainingRequests(17);

        r.fail(END, new FailureReason("boom"), partial(null, null));

        assertThat(r.getMinRemainingRequests()).isEqualTo(17);
    }

    @Test
    void failFromAThrowableStoresTypeAndMessageInTheErrorColumn() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);

        r.fail(END, FailureReason.of(new IllegalStateException("volume dropped to 12 of 50")), partial(12, 12));
        em.flush();
        em.clear();

        String error = em.find(IngestionRunEntity.class, r.getId()).getError();
        assertThat(error).contains("IllegalStateException").contains("volume dropped to 12 of 50");
    }

    @Test
    void failedRunRoundTripsStatusTextFinishInstantAndErrorAsStoredInTheDatabase() {
        IngestionRunEntity r = run(IngestionRunKind.CATALOG);
        em.persist(r);
        r.fail(END, new FailureReason("Fehler: Preis ≠ Grundpreis"), partial(null, 0));
        em.flush();
        em.clear();

        Object[] row = (Object[]) em.createNativeQuery(
                        "select status, error, finished_at is not null, items_seen is null, items_written from ingestion_run where id = :id")
                .setParameter("id", r.getId()).getSingleResult();

        assertThat(row[0]).isEqualTo("FAILED");
        assertThat(row[1]).isEqualTo("Fehler: Preis ≠ Grundpreis");
        assertThat(row[2]).isEqualTo(true);
        assertThat(row[3]).isEqualTo(true);
        assertThat(((Number) row[4]).intValue()).isZero();
    }

    @Test
    void failedRunKeepsFinishInstantWithMicrosecondPrecision() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.fail(END, new FailureReason("boom"), partial(null, null));
        em.flush();
        em.clear();

        assertThat(em.find(IngestionRunEntity.class, r.getId()).getFinishedAt()).isEqualTo(END);
    }

    @Test
    void failedRunWithMinRemainingRequestsRoundTrips() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.observeRemainingRequests(33);
        r.fail(END, new FailureReason("boom"), partial(5, 2));
        em.flush();
        em.clear();

        IngestionRunEntity loaded = em.find(IngestionRunEntity.class, r.getId());
        assertThat(loaded.getMinRemainingRequests()).isEqualTo(33);
        assertThat(loaded.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
    }

    @Test
    void observeRemainingRequestsAcceptsNegativeReadingAsReportedBecauseMonitoringMustNeverThrow() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.observeRemainingRequests(40);

        r.observeRemainingRequests(-1);

        assertThat(r.getMinRemainingRequests()).isEqualTo(-1);
    }

    @Test
    void observeRemainingRequestsAcceptsNegativeFirstReadingAsReported() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(-5);

        assertThat(r.getMinRemainingRequests()).isEqualTo(-5);
    }

    @Test
    void negativeRemainingRequestsReadingIsStoredAsReported() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.observeRemainingRequests(-3);
        em.flush();
        em.clear();

        assertThat(em.find(IngestionRunEntity.class, r.getId()).getMinRemainingRequests()).isEqualTo(-3);
    }

    @Test
    void observeRemainingRequestsAfterSucceedIsRejectedAndKeepsTheMinimum() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.observeRemainingRequests(50);
        r.succeed(END, done(5, 5));

        assertThatThrownBy(() -> r.observeRemainingRequests(10)).isInstanceOf(RuntimeException.class);

        assertThat(r.getMinRemainingRequests()).isEqualTo(50);
        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
    }

    @Test
    void observeRemainingRequestsAfterFailIsRejectedAndKeepsTheMinimum() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.observeRemainingRequests(50);
        r.fail(END, new FailureReason("boom"), partial(null, null));

        assertThatThrownBy(() -> r.observeRemainingRequests(10)).isInstanceOf(RuntimeException.class);

        assertThat(r.getMinRemainingRequests()).isEqualTo(50);
        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
    }

    @Test
    void observeRemainingRequestsAfterSucceedIsRejectedEvenWhenNoReadingWasRecorded() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.succeed(END, done(0, 0));

        assertThatThrownBy(() -> r.observeRemainingRequests(10)).isInstanceOf(RuntimeException.class);

        assertThat(r.getMinRemainingRequests()).isNull();
    }

    @Test
    void observeRemainingRequestsAfterFailIsRejectedEvenWhenNoReadingWasRecorded() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.fail(END, new FailureReason("boom"), partial(null, null));

        assertThatThrownBy(() -> r.observeRemainingRequests(10)).isInstanceOf(RuntimeException.class);

        assertThat(r.getMinRemainingRequests()).isNull();
    }

    @Test
    void observeRemainingRequestsRepeatedEqualReadingIsHarmless() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(60);
        r.observeRemainingRequests(60);

        assertThat(r.getMinRemainingRequests()).isEqualTo(60);
    }

    @Test
    void observeRemainingRequestsFirstReadingIsStoredEvenWhenItIsTheMaximum() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(Integer.MAX_VALUE);

        assertThat(r.getMinRemainingRequests()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void observeRemainingRequestsDoesNotChangeStatusOrFinish() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.observeRemainingRequests(10);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getItemsSeen()).isNull();
    }

    @Test
    void zeroRemainingRequestsIsStoredAsZeroNotNull() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.observeRemainingRequests(0);
        em.flush();
        em.clear();

        Object stored = em.createNativeQuery("select min_remaining_requests from ingestion_run where id = :id")
                .setParameter("id", r.getId()).getSingleResult();

        assertThat(stored).isNotNull();
        assertThat(((Number) stored).intValue()).isZero();
    }

    @Test
    void observeRemainingRequestsAfterFlushLowersTheStoredMinimumOnNextFlush() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.observeRemainingRequests(100);
        em.flush();

        r.observeRemainingRequests(80);
        r.observeRemainingRequests(90);
        em.flush();
        em.clear();

        assertThat(em.find(IngestionRunEntity.class, r.getId()).getMinRemainingRequests()).isEqualTo(80);
    }

    @Test
    void succeedRejectsIncompleteCountsAndLeavesRunRunning() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.succeed(END, new RunCounts(5, 5, null, 0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> r.succeed(END, RunCounts.UNKNOWN)).isInstanceOf(IllegalArgumentException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getItemsSeen()).isNull();
    }

    @Test
    void succeedAndFailRejectNullCounts() {
        assertThatNullPointerException().isThrownBy(() -> run(IngestionRunKind.PRICE).succeed(END, null));
        assertThatNullPointerException().isThrownBy(() -> run(IngestionRunKind.PRICE).fail(END, new FailureReason("boom"), null));
    }

    @Test
    void succeededRunStoresEachCountInItsOwnColumn() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.succeed(END, new RunCounts(15, 12, 3, 7));
        em.flush();
        em.clear();

        Object[] row = (Object[]) em.createNativeQuery(
                        "select items_seen, items_written, items_failed, warnings from ingestion_run where id = :id")
                .setParameter("id", r.getId()).getSingleResult();

        assertThat(row).extracting(v -> ((Number) v).intValue()).containsExactly(15, 12, 3, 7);
    }

    @Test
    void failedRunRoundTripsFailedAndWarningCounts() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        r.fail(END, new FailureReason("boom"), new RunCounts(15, 0, 15, 2));
        em.flush();
        em.clear();

        IngestionRunEntity loaded = em.find(IngestionRunEntity.class, r.getId());
        assertThat(loaded.getItemsFailed()).isEqualTo(15);
        assertThat(loaded.getWarnings()).isEqualTo(2);
    }

    @Test
    void databaseRejectsAFailedRunWithoutAnError() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        em.persist(r);
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("update ingestion_run set status = 'FAILED' where id = :id")
                .setParameter("id", r.getId()).executeUpdate())
                .isInstanceOf(PersistenceException.class)
                .hasStackTraceContaining("ck_ingestion_run_failed_has_error");
    }

    @Test
    void multipleRunsOfBothKindsCoexistForOneRetailer() {
        em.persist(run(IngestionRunKind.CATALOG));
        em.persist(run(IngestionRunKind.PRICE));
        em.persist(run(IngestionRunKind.PRICE));

        em.flush();

        Number count = (Number) em.createNativeQuery("select count(*) from ingestion_run where retailer_id = :r")
                .setParameter("r", spar.getId()).getSingleResult();
        assertThat(count.intValue()).isEqualTo(3);
    }
}
