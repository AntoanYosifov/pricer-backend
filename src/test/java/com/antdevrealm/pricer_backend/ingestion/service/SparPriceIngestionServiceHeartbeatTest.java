package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatProperties;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static com.antdevrealm.pricer_backend.ingestion.service.SparPriceResponses.priced;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Truncate, not rollback: the runner commits its own transactions.
@IntegrationTest
class SparPriceIngestionServiceHeartbeatTest {

    // Low on purpose: most tests here mix outcomes and are not about the drop check.
    private static final int MIN_PRICED_PERCENT = 1;
    private static final String CHECK = "/check";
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

    private static HeartbeatClient heartbeat(String url) {
        return new HeartbeatClient(RestClient.builder(),
                new HeartbeatProperties(url, Duration.ofSeconds(1), Duration.ofMillis(300)));
    }

    private SparPriceIngestionService runner(HeartbeatClient heartbeat, PriceObservationWriter writer, int floor) {
        SparIngestionProperties properties = new SparIngestionProperties(Duration.ZERO, floor, MIN_PRICED_PERCENT);
        return new SparPriceIngestionService(new SparPriceFetchService(source, properties, CLOCK), properties,
                writer, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                heartbeat, CLOCK);
    }

    private SparPriceIngestionService runner() {
        return runner(heartbeat(monitor.baseUrl() + CHECK), writer, 0);
    }

    private static List<String> pings() {
        return monitor.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .sorted(Comparator.comparing(r -> r.getLoggedDate()))
                .map(r -> r.getUrl() + " " + r.getBodyAsString().replace('\n', ' '))
                .toList();
    }

    private void assertSucceededWithBothRows(UUID runId) {
        assertThat(jdbc.queryForMap("SELECT status, items_seen, items_written, items_failed, error FROM ingestion_run WHERE id = ?", runId))
                .containsEntry("status", "SUCCESS").containsEntry("items_seen", 2)
                .containsEntry("items_written", 2).containsEntry("items_failed", 0).containsEntry("error", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class)).isEqualTo(2);
    }

    @Test
    void aSuccessfulRunPingsStartThenSuccess() {
        UUID runId = runner().run();

        assertThat(pings()).containsExactlyInAnyOrder(
                CHECK + "/start status=RUNNING",
                CHECK + " status=SUCCESS run_id=" + runId + " items_written=2");
    }

    @Test
    void startGoesOutBeforeTheFirstFetchAndSuccessAfterTheCommit() {
        List<String> order = new ArrayList<>();
        HeartbeatClient heartbeat = mock(HeartbeatClient.class);
        doAnswer(call -> order.add("start")).when(heartbeat).started();
        when(source.fetch(anyString(), anyString())).thenAnswer(call -> {
            order.add(TransactionSynchronizationManager.isActualTransactionActive() ? "fetch in a transaction" : "fetch");
            return priced("1.70", 900);
        });
        doAnswer(call -> {
            order.add("success");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertSucceededWithBothRows(call.getArgument(0));
            return null;
        }).when(heartbeat).succeeded(any(), anyInt());

        runner(heartbeat, writer, 0).run();

        assertThat(order).containsExactly("start", "fetch", "fetch", "success");
    }

    @Test
    void aRunThatEndsFailedPingsFailWithItsReason() {
        when(source.fetch(anyString(), anyString()))
                .thenThrow(new IllegalStateException("blocked"));

        UUID runId = runner().run();

        assertThat(pings()).containsExactlyInAnyOrder(
                CHECK + "/start status=RUNNING",
                CHECK + "/fail status=FAILED run_id=" + runId
                        + " items_written=0 reason=only 0 of 2 listings priced,"
                        + " below the minimum of 1%: 0 unavailable, 2 failed");
    }

    @Test
    void aRunStoppedEarlyPingsFailWithWhatItWrote() {
        UUID runId = runner(heartbeat(monitor.baseUrl() + CHECK), writer, 901).run();

        assertThat(pings()).hasSize(2).anySatisfy(ping -> assertThat(ping)
                .startsWith(CHECK + "/fail status=FAILED run_id=" + runId + " items_written=1 reason=stopped after 1 of 2"));
    }

    @Test
    void aCrashPingsFailWithoutTheExceptionMessage() {
        PriceObservationWriter failing = mock(PriceObservationWriter.class);
        when(failing.write(anyList()))
                .thenThrow(new DataIntegrityViolationException("Failing row contains (1.59)"));

        UUID runId = runner(heartbeat(monitor.baseUrl() + CHECK), failing, 0).run();

        assertThat(pings()).containsExactlyInAnyOrder(
                CHECK + "/start status=RUNNING",
                CHECK + "/fail status=FAILED run_id=" + runId
                        + " reason=org.springframework.dao.DataIntegrityViolationException");
        assertThat(jdbc.queryForObject("SELECT error FROM ingestion_run WHERE id = ?", String.class, runId))
                .contains("1.59");
    }

    @Test
    void anErrorPingsFailAndIsStillThrown() {
        when(source.fetch(anyString(), anyString())).thenThrow(new OutOfMemoryError("test"));

        assertThatThrownBy(() -> runner().run()).isInstanceOf(OutOfMemoryError.class);

        assertThat(pings()).hasSize(2).anySatisfy(ping -> assertThat(ping)
                .startsWith(CHECK + "/fail").endsWith("reason=java.lang.OutOfMemoryError"));
    }

    @Test
    void anInterruptedRunIsRecordedPingsFailAndStaysInterrupted() {
        when(source.fetch(anyString(), anyString())).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            BigDecimal price = new BigDecimal("1.70");
            return new SparPriceResponse.Priced(new SparPriceDto(call.getArgument(0), price, price, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, List.of("first", "second")), 900);
        });

        UUID runId = runner().run();
        // Also clears the flag, so the checks below can use the database.
        boolean stillInterrupted = Thread.interrupted();

        assertThat(stillInterrupted).isTrue();
        assertThat(jdbc.queryForMap("SELECT * FROM ingestion_run WHERE id = ?", runId))
                .containsEntry("status", "FAILED").containsEntry("items_seen", 1)
                .containsEntry("items_written", null).containsEntry("items_failed", 0).containsEntry("warnings", 2);
        assertThat(pings()).containsExactlyInAnyOrder(
                CHECK + "/start status=RUNNING",
                CHECK + "/fail status=FAILED run_id=" + runId + " reason=java.lang.InterruptedException");
    }

    @Test
    void aMissingRetailerPingsFailWithoutARunId() {
        truncate();

        assertThatIllegalStateException().isThrownBy(() -> runner().run()).withMessageContaining("not seeded");

        assertThat(pings()).containsExactlyInAnyOrder(
                CHECK + "/start status=RUNNING",
                CHECK + "/fail status=FAILED reason=java.lang.IllegalStateException");
    }

    @Test
    void withoutAUrlTheRunMakesNoPings() {
        assertSucceededWithBothRows(runner(heartbeat(""), writer, 0).run());

        assertThat(pings()).isEmpty();
    }

    @Test
    void aMonitorAnswering500DoesNotChangeTheRun() {
        answer(aResponse().withStatus(500));

        assertSucceededWithBothRows(runner().run());

        assertThat(pings()).hasSize(2);
    }

    @Test
    void aMonitorThatTimesOutDoesNotChangeTheRun() {
        answer(ok().withFixedDelay(1_000));

        assertSucceededWithBothRows(runner().run());
    }
}
