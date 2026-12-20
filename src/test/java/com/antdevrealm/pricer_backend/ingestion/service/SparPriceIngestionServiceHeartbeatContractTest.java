package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatProperties;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.antdevrealm.pricer_backend.ingestion.service.SparPriceResponses.priced;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Adversarial contract tests for the heartbeat wiring of issue #33. Truncate, not rollback: the runner commits its
 * own transactions.
 */
@IntegrationTest
class SparPriceIngestionServiceHeartbeatContractTest {

    // Low on purpose: most tests here mix outcomes and are not about the drop check.
    private static final int MIN_PRICED_PERCENT = 1;
    private static final String SECRET = "d41d8cd9-secret-check";
    private static final String CHECK = "/" + SECRET;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T05:30:00Z"), ZoneId.of("Europe/Vienna"));

    @RegisterExtension
    static WireMockExtension monitor = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @Autowired JdbcTemplate jdbc;
    @Autowired PriceObservationWriter writer;
    @Autowired RetailerRepository retailerRepo;
    @Autowired OutletRepository outletRepo;
    @Autowired RetailerProductRepository retailerProductRepo;
    @Autowired IngestionRunRepository ingestionRunRepo;
    @Autowired PlatformTransactionManager transactionManager;

    private final SparPriceSource source = mock(SparPriceSource.class);

    @BeforeEach
    void seed() {
        truncate();
        UUID retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '8999', 'national', true) RETURNING id", retailer);
        UUID category = id("INSERT INTO category (slug) VALUES ('c') RETURNING id");
        for (String articleId : List.of("1000001", "1000002")) {
            UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, 'p', ?, 'WEIGHT') RETURNING id",
                    "p" + articleId, category);
            id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, ?, 'https://example.org/p') RETURNING id",
                    retailer, product, articleId);
        }
        when(source.fetch(anyString(), anyString()))
                .thenAnswer(call -> priced("1.70", 900));
        answer(ok());
    }

    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private static void answer(ResponseDefinitionBuilder response) {
        monitor.stubFor(post(anyUrl()).willReturn(response));
    }

    private static HeartbeatClient heartbeat() {
        return new HeartbeatClient(RestClient.builder(),
                new HeartbeatProperties(monitor.baseUrl() + CHECK, Duration.ofSeconds(1), Duration.ofMillis(300)));
    }

    private SparPriceIngestionService runner(HeartbeatClient heartbeat, PriceObservationWriter writer) {
        SparIngestionProperties properties = new SparIngestionProperties(Duration.ZERO, 0, MIN_PRICED_PERCENT);
        return new SparPriceIngestionService(new SparPriceFetchService(source, properties, CLOCK), properties,
                writer, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                heartbeat, CLOCK);
    }

    private SparPriceIngestionService runner() {
        return runner(heartbeat(), writer);
    }

    private static List<String> paths() {
        return monitor.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .sorted(Comparator.comparing(r -> r.getLoggedDate()))
                .map(r -> r.getUrl())
                .toList();
    }

    private void failEverySourceCall() {
        when(source.fetch(anyString(), anyString())).thenThrow(new IllegalStateException("blocked"));
    }

    private void assertSucceededWithBothRows(UUID runId) {
        assertThat(jdbc.queryForMap("SELECT status, items_seen, items_written, items_failed, error FROM ingestion_run WHERE id = ?", runId))
                .containsEntry("status", "SUCCESS").containsEntry("items_seen", 2)
                .containsEntry("items_written", 2).containsEntry("items_failed", 0).containsEntry("error", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class)).isEqualTo(2);
    }

    private void assertNoSecretStored() {
        assertThat(jdbc.queryForList("SELECT ingestion_run::text FROM ingestion_run", String.class))
                .isNotEmpty().allSatisfy(row -> assertThat(row).doesNotContain(SECRET));
    }

    @Test
    void theFailPingGoesOutAfterTheFailedRowIsCommitted() {
        failEverySourceCall();
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        AtomicReference<Boolean> inTransaction = new AtomicReference<>();
        HeartbeatClient heartbeat = mock(HeartbeatClient.class);
        doAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            seen.set(jdbc.queryForMap("SELECT status, items_written FROM ingestion_run WHERE id = ?", (UUID) call.getArgument(0)));
            return null;
        }).when(heartbeat).failed(any(), any(), any());

        runner(heartbeat, writer).run();

        assertThat(inTransaction.get()).isFalse();
        assertThat(seen.get()).containsEntry("status", "FAILED").containsEntry("items_written", 0);
    }

    @Test
    void theFailPingAfterACrashGoesOutAfterTheFailedRowIsCommitted() {
        PriceObservationWriter failing = mock(PriceObservationWriter.class);
        when(failing.write(anyList())).thenThrow(new DataIntegrityViolationException("boom"));
        AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
        AtomicReference<Boolean> inTransaction = new AtomicReference<>();
        HeartbeatClient heartbeat = mock(HeartbeatClient.class);
        doAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            seen.set(jdbc.queryForMap("SELECT status FROM ingestion_run WHERE id = ?", (UUID) call.getArgument(0)));
            return null;
        }).when(heartbeat).failed(any(), any(), any());

        runner(heartbeat, failing).run();

        assertThat(inTransaction.get()).isFalse();
        assertThat(seen.get()).containsEntry("status", "FAILED");
    }

    @Test
    void aStartPingThatCannotBeDeliveredDoesNotStopTheRunAndTheSuccessPingStillGoesOut() {
        monitor.stubFor(post(urlEqualTo(CHECK + "/start")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertSucceededWithBothRows(runner().run());

        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK);
    }

    @ParameterizedTest
    @EnumSource(Fault.class)
    void aBrokenMonitorLeavesTheRunSuccessfulWithOneAttemptPerPing(Fault fault) {
        answer(aResponse().withFault(fault));

        assertSucceededWithBothRows(runner().run());

        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK);
    }

    @Test
    void aTimingOutMonitorGetsExactlyOneAttemptPerPing() {
        answer(ok().withFixedDelay(1_000));

        assertSucceededWithBothRows(runner().run());

        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK);
    }

    @Test
    void aFailedRunStaysFailedWhenTheFailPingIsRejected() {
        failEverySourceCall();
        answer(aResponse().withStatus(500));

        UUID runId = runner().run();

        assertThat(jdbc.queryForMap("SELECT status, items_written, items_failed, error FROM ingestion_run WHERE id = ?", runId))
                .containsEntry("status", "FAILED").containsEntry("items_written", 0).containsEntry("items_failed", 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class)).isZero();
        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK + "/fail");
        assertNoSecretStored();
    }

    @Test
    void aSuccessfulRunStoresNothingOfTheUrl() {
        runner().run();

        assertNoSecretStored();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE price_observation::text LIKE ?",
                Integer.class, "%" + SECRET + "%")).isZero();
    }

    @Test
    void aMissingRetailerStillThrowsItsOwnErrorWhenTheMonitorIsDown() {
        truncate();
        answer(ok().withFixedDelay(1_000));

        assertThatIllegalStateException().isThrownBy(() -> runner().run()).withMessageContaining("not seeded");

        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK + "/fail");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run", Integer.class)).isZero();
    }

    @Test
    void aMissingRetailerWithoutAUrlThrowsAndMakesNoCalls() {
        truncate();
        HeartbeatClient silent = new HeartbeatClient(RestClient.builder(),
                new HeartbeatProperties("", Duration.ofSeconds(1), Duration.ofMillis(300)));

        assertThatIllegalStateException().isThrownBy(() -> runner(silent, writer).run()).withMessageContaining("not seeded");

        assertThat(monitor.getAllServeEvents()).isEmpty();
    }

    @Test
    void aMissingOutletPingsFailAndNeverSuccess() {
        jdbc.execute("DELETE FROM outlet");

        UUID runId = runner().run();

        assertThat(paths()).containsExactlyInAnyOrder(CHECK + "/start", CHECK + "/fail");
        assertThat(jdbc.queryForObject("SELECT status FROM ingestion_run WHERE id = ?", String.class, runId))
                .isEqualTo("FAILED");
    }

    @Test
    void twoRunsOnTheSameDayPingTwiceEachAndLeaveOneRowPerObservation() {
        runner().run();
        runner().run();

        assertThat(paths()).hasSize(4).containsOnly(CHECK + "/start", CHECK);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run", Integer.class)).isEqualTo(2);
    }
}
