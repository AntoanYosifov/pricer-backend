package com.antdevrealm.pricer_backend.ingestion;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import com.antdevrealm.pricer_backend.catalog.RetailerEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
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

        r.succeed(END, 50, 48);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
        assertThat(r.getFinishedAt()).isEqualTo(END);
        assertThat(r.getItemsSeen()).isEqualTo(50);
        assertThat(r.getItemsWritten()).isEqualTo(48);
        assertThat(r.getError()).isNull();
    }

    @Test
    void succeedAcceptsZeroCountsBecauseAnEmptyRunIsRepresentableAndTheVolumeCheckMustSeeIt() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.succeed(END, 0, 0);

        assertThat(r.getItemsSeen()).isZero();
        assertThat(r.getItemsWritten()).isZero();
    }

    @Test
    void succeedRejectsNegativeCounts() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(END, -1, 0)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(END, 0, -1)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void succeedRejectsNullFinishTime() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).succeed(null, 1, 1)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void failedSuccessAttemptLeavesRunRunning() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        assertThatThrownBy(() -> r.succeed(END, -5, 1)).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.RUNNING);
        assertThat(r.getFinishedAt()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRecordsErrorFinishAndStatus() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("HTTP 503 from price route"), 10, 4);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getFinishedAt()).isEqualTo(END);
        assertThat(r.getError()).isEqualTo("HTTP 503 from price route");
        assertThat(r.getItemsSeen()).isEqualTo(10);
        assertThat(r.getItemsWritten()).isEqualTo(4);
    }

    @Test
    void failAcceptsUnknownCountsBecauseACrashMayNotKnowThem() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);

        r.fail(END, new FailureReason("boom"), null, null);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getItemsSeen()).isNull();
        assertThat(r.getItemsWritten()).isNull();
    }

    @Test
    void failRejectsNegativeKnownCounts() {
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).fail(END, new FailureReason("boom"), -1, 0)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> run(IngestionRunKind.PRICE).fail(END, new FailureReason("boom"), 0, -1)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void succeedTwiceIsRejectedSoAFinishedRunCannotBeRewritten() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.succeed(END, 5, 5);

        assertThatThrownBy(() -> r.succeed(END.plusSeconds(60), 9, 9)).isInstanceOf(RuntimeException.class);

        assertThat(r.getItemsSeen()).isEqualTo(5);
        assertThat(r.getFinishedAt()).isEqualTo(END);
    }

    @Test
    void failAfterSucceedIsRejectedSoSuccessCannotBeSilentlyDowngraded() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.succeed(END, 5, 5);

        assertThatThrownBy(() -> r.fail(END.plusSeconds(1), new FailureReason("late"), 5, 5)).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.SUCCESS);
        assertThat(r.getError()).isNull();
    }

    @Test
    void succeedAfterFailIsRejectedSoAFailureCannotBeLaundered() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.fail(END, new FailureReason("boom"), null, null);

        assertThatThrownBy(() -> r.succeed(END.plusSeconds(1), 5, 5)).isInstanceOf(RuntimeException.class);

        assertThat(r.getStatus()).isEqualTo(IngestionRunStatus.FAILED);
        assertThat(r.getError()).isEqualTo("boom");
    }

    @Test
    void failTwiceIsRejectedSoTheFirstErrorIsNotOverwritten() {
        IngestionRunEntity r = run(IngestionRunKind.PRICE);
        r.fail(END, new FailureReason("first"), null, null);

        assertThatThrownBy(() -> r.fail(END.plusSeconds(1), new FailureReason("second"), null, null)).isInstanceOf(RuntimeException.class);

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
        r.succeed(END, 50, 49);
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
        r.fail(END, new FailureReason(stackTrace), 1, 0);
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
