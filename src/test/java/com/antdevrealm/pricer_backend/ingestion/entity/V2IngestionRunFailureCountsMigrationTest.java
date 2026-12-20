package com.antdevrealm.pricer_backend.ingestion.entity;

import com.antdevrealm.pricer_backend.IntegrationTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V2 migration, issue #30: the two new columns and the named CHECK, seen from SQL, not through the entity. */
@IntegrationTest
@Transactional
class V2IngestionRunFailureCountsMigrationTest {

    private static final String CHECK = "ck_ingestion_run_failed_has_error";

    @Autowired
    EntityManager em;

    UUID retailer;

    @BeforeEach
    void persistRetailer() {
        retailer = (UUID) em.createNativeQuery(
                "insert into retailer (code, name, website_url) values ('qa', 'QA', 'https://example.org') returning id")
                .getSingleResult();
    }

    private int insertRun(String status, String error) {
        return em.createNativeQuery("""
                insert into ingestion_run (retailer_id, kind, status, started_at, error)
                values (:r, 'PRICE', :s, now(), :e)""")
                .setParameter("r", retailer).setParameter("s", status).setParameter("e", error).executeUpdate();
    }

    @Test
    @SuppressWarnings("unchecked")
    void newColumnsAreNullableIntegers() {
        List<Object[]> columns = em.createNativeQuery("""
                select column_name, data_type, is_nullable from information_schema.columns
                where table_name = 'ingestion_run' and column_name in ('items_failed', 'warnings')
                order by column_name""").getResultList();

        assertThat(columns).hasSize(2);
        assertThat(columns).allSatisfy(c -> {
            assertThat(c[1]).isEqualTo("integer");
            assertThat(c[2]).isEqualTo("YES");
        });
    }

    @Test
    void aRunInsertedWithoutTheNewColumnsKeepsThemNull() {
        insertRun("RUNNING", null);

        Object[] row = (Object[]) em.createNativeQuery(
                "select items_failed, warnings from ingestion_run where retailer_id = :r")
                .setParameter("r", retailer).getSingleResult();

        assertThat(row).containsExactly(null, null);
    }

    @Test
    void insertingAFailedRunWithoutAnErrorIsRejectedByTheNamedCheck() {
        assertThatThrownBy(() -> insertRun("FAILED", null))
                .isInstanceOf(PersistenceException.class)
                .hasStackTraceContaining(CHECK);
    }

    @Test
    void insertingAFailedRunWithAnErrorIsAccepted() {
        assertThat(insertRun("FAILED", "boom")).isEqualTo(1);
    }

    @Test
    void successAndRunningRowsNeedNoError() {
        assertThat(insertRun("SUCCESS", null)).isEqualTo(1);
        assertThat(insertRun("RUNNING", null)).isEqualTo(1);
    }

    @Test
    void clearingTheErrorOfAFailedRunIsRejectedByTheNamedCheck() {
        insertRun("FAILED", "boom");

        assertThatThrownBy(() -> em.createNativeQuery("update ingestion_run set error = null where retailer_id = :r")
                .setParameter("r", retailer).executeUpdate())
                .isInstanceOf(PersistenceException.class)
                .hasStackTraceContaining(CHECK);
    }

    @Test
    void theOriginalStatusAndKindChecksStillHold() {
        assertThatThrownBy(() -> insertRun("DONE", "x"))
                .isInstanceOf(PersistenceException.class)
                .hasStackTraceContaining("ck_ingestion_run_status");
    }
}
