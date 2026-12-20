package com.antdevrealm.pricer_backend.ingestion.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.spar.SparApiProperties;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceHttpClient;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceParser;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceResponse;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Adversarial contract tests for issue #30, written from the issue, CLAUDE.md, the V1/V2 migrations and the
 * public constructor signatures only. Truncate, not rollback: the runner commits its own transactions.
 */
@IntegrationTest
class SparPriceIngestionServiceContractTest {

    // Low on purpose: most tests here mix outcomes and are not about the drop check.
    private static final int MIN_PRICED_PERCENT = 1;
    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String OUTLET = "8999";
    private static final String A1 = "1000001";
    private static final String A2 = "1000002";
    private static final String A3 = "1000003";
    private static final String A4 = "1000004";
    private static final String A5 = "1000005";
    // 23:30 UTC is already the next day in Vienna: observed_on must follow the Clock's zone.
    private static final Instant NOW = Instant.parse("2026-12-13T23:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneId.of("Europe/Vienna"));
    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @TempDir
    Path archiveRoot;

    @Autowired JdbcTemplate jdbc;
    @Autowired PriceObservationWriter writer;
    @Autowired RetailerRepository retailerRepo;
    @Autowired OutletRepository outletRepo;
    @Autowired RetailerProductRepository retailerProductRepo;
    @Autowired IngestionRunRepository ingestionRunRepo;
    @Autowired PlatformTransactionManager transactionManager;

    private final HeartbeatClient heartbeat = mock(HeartbeatClient.class);

    UUID retailer;
    UUID category;

    @BeforeEach
    void seed() {
        cleanUp();
        retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '" + OUTLET + "', 'national', true) RETURNING id", retailer);
        category = id("INSERT INTO category (slug) VALUES ('c') RETURNING id");
        for (String articleId : List.of(A1, A2, A3, A4)) {
            listing(retailer, articleId);
        }
    }

    @AfterEach
    void cleanUp() {
        jdbc.execute("DROP TRIGGER IF EXISTS qa_block_failed_run ON ingestion_run");
        jdbc.execute("DROP FUNCTION IF EXISTS qa_block_failed_run()");
        jdbc.execute("DROP TRIGGER IF EXISTS qa_block_success_run ON ingestion_run");
        jdbc.execute("DROP FUNCTION IF EXISTS qa_block_success_run()");
        jdbc.execute("DROP TRIGGER IF EXISTS qa_block_unavailable ON price_observation");
        jdbc.execute("DROP FUNCTION IF EXISTS qa_block_unavailable()");
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private void listing(UUID forRetailer, String articleId) {
        UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, 'p', ?, 'WEIGHT') RETURNING id",
                "p" + forRetailer + articleId, category);
        id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, ?, 'https://example.org/p') RETURNING id",
                forRetailer, product, articleId);
    }

    private SparPriceHttpClient wireMockClient(String priceUrl) {
        SparApiProperties api = new SparApiProperties(priceUrl, "pricer-test", Duration.ofSeconds(1), Duration.ofSeconds(1));
        return new SparPriceHttpClient(RestClient.builder(), api);
    }

    private SparPriceIngestionService runnerOver(SparPriceSource source, PriceObservationWriter w, Duration delay, int floor) {
        SparIngestionProperties properties = new SparIngestionProperties(delay, floor, MIN_PRICED_PERCENT);
        return new SparPriceIngestionService(new SparPriceFetchService(source, properties, CLOCK), properties,
                w, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                heartbeat, CLOCK);
    }

    private SparPriceSource sourceOver(SparPriceHttpClient http) {
        return new SparPriceSource(http, new RawPayloadArchive(archiveRoot), new SparPriceParser(), CLOCK);
    }

    private SparPriceIngestionService runner(int floor) {
        return runnerOver(sourceOver(wireMockClient(spar.baseUrl() + ROUTE)), writer, Duration.ZERO, floor);
    }

    private SparPriceIngestionService runner(int floor, PriceObservationWriter w) {
        return runnerOver(sourceOver(wireMockClient(spar.baseUrl() + ROUTE)), w, Duration.ZERO, floor);
    }

    private static void stub(String articleId, ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(articleId))
                .withQueryParam("outlet", equalTo(OUTLET))
                .willReturn(response));
    }

    private static String fixture(String name) {
        try {
            return Files.readString(Path.of("src/test/resources/fixtures/spar/" + name));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pricedBody(String articleId, String price, String extraFields) {
        return "{\"articleId\":\"" + articleId + "\",\"calculatedPrice\":" + price + extraFields + "}";
    }

    private static ResponseDefinitionBuilder priced(String articleId, String price, Integer remaining) {
        ResponseDefinitionBuilder r = ok(pricedBody(articleId, price, ""));
        return remaining == null ? r : r.withHeader("x-remaining-requests", String.valueOf(remaining));
    }

    private static ResponseDefinitionBuilder noPrice(Integer remaining) {
        ResponseDefinitionBuilder r = aResponse().withStatus(404).withBody(fixture("price-no-price-404.json"));
        return remaining == null ? r : r.withHeader("x-remaining-requests", String.valueOf(remaining));
    }

    private Map<String, Object> runRow(UUID runId) {
        return jdbc.queryForMap("SELECT * FROM ingestion_run WHERE id = ?", runId);
    }

    private Map<String, Object> observation(String articleId) {
        return jdbc.queryForMap("""
                SELECT po.* FROM price_observation po
                JOIN retailer_product rp ON rp.id = po.retailer_product_id
                WHERE rp.external_id = ?""", articleId);
    }

    private int observationCount() {
        return jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private static final List<String> SOURCE_COLUMNS = List.of(
            "source_price_date", "price", "regular_price", "omnibus_price", "unit_price", "source_unit_price",
            "source_unit_quantity", "source_unit", "on_promotion", "has_promotion_price", "everyday_low_price",
            "price_reduced", "price_reduced_since", "price_reduction_reason", "multibuy_discount",
            "percentage_discount", "app_voucher");

    // ------------------------------------------------------------------------------------ run record

    @Test
    void runningRowIsCommittedAndVisibleToAnotherConnectionBeforeTheFirstFetch() {
        SparPriceSource source = mock(SparPriceSource.class);
        List<Map<String, Object>> visibleAtFirstFetch = new CopyOnWriteArrayList<>();
        when(source.fetch(anyString(), anyString())).thenAnswer(inv -> {
            if (visibleAtFirstFetch.isEmpty()) {
                visibleAtFirstFetch.addAll(jdbc.queryForList(
                        "SELECT status, kind, started_at, finished_at, items_seen, items_written, error FROM ingestion_run"));
            }
            return new SparPriceResponse.NoPrice(inv.getArgument(0), 900);
        });

        runnerOver(source, writer, Duration.ZERO, 0).run();

        assertThat(visibleAtFirstFetch).hasSize(1);
        Map<String, Object> running = visibleAtFirstFetch.get(0);
        assertThat(running.get("status")).isEqualTo("RUNNING");
        assertThat(running.get("kind")).isEqualTo("PRICE");
        assertThat(running.get("finished_at")).isNull();
        assertThat(running.get("items_seen")).isNull();
        assertThat(running.get("items_written")).isNull();
        assertThat(running.get("error")).isNull();
    }

    @Test
    void runTimestampsComeFromTheInjectedClockAndNeverLeaveTheRunRunning() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", 900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> row = runRow(runId);
        assertThat(row.get("status")).isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("SELECT started_at FROM ingestion_run WHERE id = ?", OffsetDateTime.class, runId).toInstant())
                .isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT finished_at FROM ingestion_run WHERE id = ?", OffsetDateTime.class, runId).toInstant())
                .isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run WHERE status = 'RUNNING'", Integer.class)).isZero();
    }

    @Test
    void everyCountGoesToItsOwnColumnWhenAllFourDiffer() {
        listing(retailer, A5);
        // A1: one warning, A2: two warnings, A3: clean, A4: 500, A5: no price -> seen 5, written 4, failed 1, warnings 3
        stub(A1, ok(pricedBody(A1, "1.59", ",\"forDate\":\"not-a-date\"")));
        stub(A2, ok(pricedBody(A2, "1.59", ",\"stattPrice\":\"x\",\"omnibusPrice\":-1")));
        stub(A3, priced(A3, "1.59", 700));
        stub(A4, aResponse().withStatus(500));
        stub(A5, noPrice(650));

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("items_seen")).isEqualTo(5);
        assertThat(run.get("items_written")).isEqualTo(4);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("warnings")).isEqualTo(3);
        assertThat(run.get("min_remaining_requests")).isEqualTo(650);
        assertThat(observationCount()).isEqualTo(4);
        assertThat((BigDecimal) observation(A1).get("price")).isEqualByComparingTo("1.59");
    }

    // ------------------------------------------------------------------------------------ per article

    @Test
    void unavailableRowHasNullInEverySourceFieldAndCarriesRunClockAndOutlet() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(0).run();

        for (String a : List.of(A1, A2, A3, A4)) {
            Map<String, Object> row = observation(a);
            assertThat(row.get("status")).isEqualTo("UNAVAILABLE");
            for (String column : SOURCE_COLUMNS) {
                assertThat(row.get(column)).as(a + "." + column).isNull();
            }
            assertThat(row.get("ingestion_run_id")).isEqualTo(runId);
            assertThat(row.get("observed_on")).isEqualTo(java.sql.Date.valueOf(DAY));
            assertThat(jdbc.queryForObject("SELECT fetched_at FROM price_observation WHERE id = ?",
                    OffsetDateTime.class, row.get("id")).toInstant()).isEqualTo(NOW);
        }
    }

    @Test
    void aRunWhereEveryArticleHasNoPriceFailsButKeepsItsUnavailableRows() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isEqualTo(4);
        assertThat(run.get("items_failed")).isEqualTo(0);
        assertThat((String) run.get("error")).contains("only 0 of 4").contains("4 unavailable, 0 failed");
        assertThat(observationCount()).isEqualTo(4);
    }

    @Test
    void pricedRowCarriesRunIdAndSourceDateDistinctFromObservedOn() {
        stub(A1, ok(pricedBody(A1, "2.5", ",\"forDate\":\"2026-11-14\"")));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> row = observation(A1);
        assertThat(row.get("status")).isEqualTo("OK");
        assertThat((BigDecimal) row.get("price")).isEqualTo(new BigDecimal("2.50"));
        assertThat(row.get("source_price_date")).isEqualTo(java.sql.Date.valueOf(LocalDate.of(2026, 11, 14)));
        assertThat(row.get("observed_on")).isEqualTo(java.sql.Date.valueOf(DAY));
        assertThat(row.get("ingestion_run_id")).isEqualTo(runId);
    }

    @Test
    void sameDayRerunThatFindsNoPriceKeepsTheEarlierPricedRow() {
        stub(A1, ok(pricedBody(A1, "1.59", ",\"stattPrice\":1.99,\"forDate\":\"2026-11-14\","
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":1,\"unit\":\"KG\"},"
                + "\"aktionsKennzeichen\":{\"inAngebot\":true}")));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        UUID first = runner(0).run();
        assertThat(observation(A1).get("status")).isEqualTo("OK");
        stub(A1, noPrice(900));

        UUID second = runner(0).run();

        Map<String, Object> row = observation(A1);
        assertThat(row.get("status")).isEqualTo("OK");
        assertThat((BigDecimal) row.get("price")).isEqualByComparingTo("1.59");
        assertThat(row.get("on_promotion")).isEqualTo(true);
        assertThat(row.get("ingestion_run_id")).isEqualTo(first);
        assertThat(observationCount()).isEqualTo(4);
        Map<String, Object> run = runRow(second);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("items_written")).isEqualTo(3);
    }

    @Test
    void sameDayRerunWhereEveryArticleOnlyLostItsPriceKeepsTheRowsAndFailsTheRun() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, ok(pricedBody(a, "1.59", "")));
        }
        runner(0).run();
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID second = runner(0).run();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE status = 'OK'", Long.class))
                .isEqualTo(4);
        Map<String, Object> run = runRow(second);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("items_written")).isEqualTo(0);
        assertThat(run.get("items_failed")).isEqualTo(0);
        assertThat((String) run.get("error")).contains("4 unavailable, 0 failed");
    }

    @Test
    void sameDayRerunThatFindsAPriceFillsTheEarlierUnavailableRow() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        runner(0).run();
        stub(A1, ok(pricedBody(A1, "1.59", ",\"aktionsKennzeichen\":{\"inAngebot\":true}")));

        UUID second = runner(0).run();

        Map<String, Object> row = observation(A1);
        assertThat(row.get("status")).isEqualTo("OK");
        assertThat((BigDecimal) row.get("price")).isEqualByComparingTo("1.59");
        assertThat(row.get("on_promotion")).isEqualTo(true);
        assertThat(row.get("ingestion_run_id")).isEqualTo(second);
        assertThat(observationCount()).isEqualTo(4);
    }

    @Test
    void sameDayRerunWhereTheArticleFailsKeepsTheEarlierRowAndItsRunId() {
        stub(A1, priced(A1, "1.59", 900));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        UUID first = runner(0).run();
        stub(A1, aResponse().withStatus(500));

        UUID second = runner(0).run();

        Map<String, Object> row = observation(A1);
        assertThat(row.get("status")).isEqualTo("OK");
        assertThat((BigDecimal) row.get("price")).isEqualByComparingTo("1.59");
        assertThat(row.get("ingestion_run_id")).isEqualTo(first);
        assertThat(runRow(second).get("items_failed")).isEqualTo(1);
        assertThat(runRow(second).get("status")).isEqualTo("FAILED");
    }

    @Test
    void articleCostsAtMostItselfWhateverTheOptionalFieldsHold() {
        // negative comparison price and a lone surrogate are accepted by the parser; whatever the
        // PriceObservationDto constructor or the database makes of them must not take the neighbours down
        stub(A1, ok(pricedBody(A1, "1.59", ",\"comparisonPrice\":{\"price\":-6.36,\"quantity\":1,\"unit\":\"kg\"}")));
        stub(A2, ok(pricedBody(A2, "1.59", ",\"aktionsKennzeichen\":{\"preisGesenkt\":"
                + "{\"isPreisGesenkt\":true,\"preisGesenktType\":\"\\ud800\"}}")));
        stub(A3, priced(A3, "1.59", 900));
        stub(A4, noPrice(900));

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isEqualTo(4);
        assertThat(run.get("items_failed")).isEqualTo(0);
        for (String a : List.of(A1, A2, A3)) {
            assertThat(observation(a).get("status")).as(a).isEqualTo("OK");
            assertThat((BigDecimal) observation(a).get("price")).as(a).isEqualByComparingTo("1.59");
        }
        assertThat(observation(A4).get("status")).isEqualTo("UNAVAILABLE");
    }

    @Test
    void anUnexpectedRuntimeExceptionFromTheSourceCostsOnlyThatArticle() {
        SparPriceSource source = mock(SparPriceSource.class);
        when(source.fetch(anyString(), anyString())).thenAnswer(inv -> {
            String article = inv.getArgument(0);
            if (article.equals(A2)) {
                throw new IllegalStateException("surprise from the adapter");
            }
            return SparPriceResponses.priced("1.59", 900);
        });

        UUID runId = runnerOver(source, writer, Duration.ZERO, 0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("items_written")).isEqualTo(3);
        assertThat(run.get("error")).isNull();
    }

    @Test
    void blankPriceUrlNeverReadsAsASuccessAndWritesNothing() {
        SparPriceIngestionService runner = runnerOver(sourceOver(wireMockClient("")), writer, Duration.ZERO, 0);

        try {
            runner.run();
        } catch (RuntimeException ignored) {
            // loud is acceptable
        }

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT status, error FROM ingestion_run");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("status")).isEqualTo("FAILED");
        assertThat(rows.get(0).get("error")).isNotNull();
        assertThat(observationCount()).isZero();
        assertThat(spar.getAllServeEvents()).isEmpty();
    }

    // ------------------------------------------------------------------------------------ the batch

    @Test
    void allObservationsGoToTheWriterInOneBatchAndItemsWrittenIsItsReturnValue() {
        stub(A1, priced(A1, "1.59", 900));
        stub(A2, noPrice(900));
        stub(A3, aResponse().withStatus(500));
        stub(A4, priced(A4, "2.00", 900));
        PriceObservationWriter fake = mock(PriceObservationWriter.class);
        when(fake.write(anyList())).thenReturn(2);

        UUID runId = runner(0, fake).run();

        verify(fake, times(1)).write(argThat((List<PriceObservationDto> batch) -> batch.size() == 3));
        Map<String, Object> run = runRow(runId);
        assertThat(run.get("items_written")).isEqualTo(2);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
    }

    @Test
    void writerReportingZeroRowsFailsTheRunEvenWhenNoArticleFailed() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", 900));
        }
        PriceObservationWriter fake = mock(PriceObservationWriter.class);
        when(fake.write(anyList())).thenReturn(0);

        UUID runId = runner(0, fake).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("no price observation written");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isEqualTo(0);
        assertThat(run.get("items_failed")).isEqualTo(0);
    }

    @Test
    void anErrorThrownByTheWriterIsRecordedNotLostAndTheRunIsNotLeftRunning() {
        stub(A1, priced(A1, "1.59", 900));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        PriceObservationWriter fake = mock(PriceObservationWriter.class);
        when(fake.write(anyList())).thenThrow(new StackOverflowError("writer blew the stack"));

        try {
            runner(0, fake).run();
        } catch (Throwable ignored) {
            // rethrowing is allowed; the row is what matters
        }

        Map<String, Object> row = jdbc.queryForMap("SELECT status, error FROM ingestion_run");
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat((String) row.get("error")).contains("StackOverflowError");
    }

    @Test
    void aDatabaseRejectionInsideTheRealBatchRollsBackEveryRowAndTheFailureIsStillRecorded() {
        jdbc.execute("""
                CREATE FUNCTION qa_block_unavailable() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.status = 'UNAVAILABLE' THEN RAISE EXCEPTION 'qa blocked observation'; END IF;
                  RETURN NEW;
                END $$""");
        jdbc.execute("CREATE TRIGGER qa_block_unavailable BEFORE INSERT OR UPDATE ON price_observation "
                + "FOR EACH ROW EXECUTE FUNCTION qa_block_unavailable()");
        stub(A1, priced(A1, "1.59", 900));
        stub(A2, noPrice(900));
        stub(A3, priced(A3, "2.00", 900));
        stub(A4, aResponse().withStatus(500));

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("qa blocked observation");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isNull();
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("finished_at")).isNotNull();
        assertThat(observationCount()).isZero();
    }

    @Test
    void ifTheResultCannotBeStoredNoPriceIsStoredEither() {
        jdbc.execute("""
                CREATE FUNCTION qa_block_success_run() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.status = 'SUCCESS' THEN RAISE EXCEPTION 'qa blocked success'; END IF;
                  RETURN NEW;
                END $$""");
        jdbc.execute("CREATE TRIGGER qa_block_success_run BEFORE UPDATE ON ingestion_run "
                + "FOR EACH ROW EXECUTE FUNCTION qa_block_success_run()");
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", 900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("qa blocked success");
        assertThat(observationCount()).isZero();
    }

    @Test
    void ifRecordingTheFailureFailsToo_theOriginalCauseIsLoggedAtErrorAndTheMonitorIsTold() {
        jdbc.execute("""
                CREATE FUNCTION qa_block_failed_run() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.status = 'FAILED' THEN RAISE EXCEPTION 'qa blocked failure write'; END IF;
                  RETURN NEW;
                END $$""");
        jdbc.execute("CREATE TRIGGER qa_block_failed_run BEFORE INSERT OR UPDATE ON ingestion_run "
                + "FOR EACH ROW EXECUTE FUNCTION qa_block_failed_run()");
        stub(A1, priced(A1, "1.59", 900));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        PriceObservationWriter fake = mock(PriceObservationWriter.class);
        when(fake.write(anyList())).thenThrow(new IllegalStateException("original boom 4711"));
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);

        try {
            runner(0, fake).run();
        } catch (Throwable ignored) {
            // the contract only fixes the log line
        } finally {
            root.detachAppender(appender);
        }

        List<ILoggingEvent> errors = appender.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
        assertThat(errors).as("an ERROR entry naming the original cause").anySatisfy(e -> {
            StringBuilder text = new StringBuilder(e.getFormattedMessage());
            for (IThrowableProxy t = e.getThrowableProxy(); t != null; t = t.getCause()) {
                text.append(' ').append(t.getMessage());
            }
            assertThat(text.toString()).contains("original boom 4711");
        });
        assertThat(jdbc.queryForObject("SELECT status FROM ingestion_run", String.class)).isEqualTo("RUNNING");
        verify(heartbeat).failed(jdbc.queryForObject("SELECT id FROM ingestion_run", UUID.class), null,
                "java.lang.IllegalStateException");
    }

    // ------------------------------------------------------------------------------------ scope of the run

    @Test
    void anotherRetailersListingsAreNeverFetchedOrWritten() {
        UUID billa = id("INSERT INTO retailer (code, name, website_url) VALUES ('billa', 'BILLA', 'https://example.org') RETURNING id");
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '" + OUTLET + "', 'online', true) RETURNING id", billa);
        listing(billa, "9999999");
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }
        stub("9999999", noPrice(900));

        UUID runId = runner(0).run();

        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo("9999999")));
        assertThat(runRow(runId).get("items_seen")).isEqualTo(4);
        assertThat(observationCount()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT retailer_id FROM ingestion_run WHERE id = ?", UUID.class, runId)).isEqualTo(retailer);
    }

    @Test
    void retailerWithoutADefaultOutletRecordsAFailedRunAndFetchesNothing() {
        jdbc.execute("UPDATE outlet SET is_default = false");
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("no default outlet");
        assertThat(run.get("finished_at")).isNotNull();
        assertThat(spar.getAllServeEvents()).isEmpty();
        assertThat(observationCount()).isZero();
    }

    @Test
    void aRunCalledInsideACallersTransactionCommitsOnItsOwnWhenTheCallerRollsBack() {
        stub(A1, priced(A1, "1.59", 900));
        stub(A2, noPrice(900));
        stub(A3, aResponse().withStatus(500));
        stub(A4, ok("not json"));

        UUID runId = new TransactionTemplate(transactionManager).execute(status -> {
            UUID id = runner(0).run();
            status.setRollbackOnly();
            return id;
        });

        assertThat(runRow(runId).get("status")).isEqualTo("SUCCESS");
        assertThat(observationCount()).isEqualTo(2);
    }

    @Test
    void aFailedBatchInsideACallersTransactionIsStillRecordedAsFailed() {
        PriceObservationWriter failing = mock(PriceObservationWriter.class);
        when(failing.write(anyList())).thenThrow(new IllegalStateException("batch broke"));
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = new TransactionTemplate(transactionManager).execute(status -> {
            UUID id = runner(0, failing).run();
            status.setRollbackOnly();
            return id;
        });

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("batch broke");
    }

    @Test
    void aRunThatCrossesMidnightPutsEveryObservationOnTheDayItStarted() {
        MovableClock clock = new MovableClock(Instant.parse("2026-12-13T22:30:00Z"), ZoneId.of("Europe/Vienna"));
        SparPriceSource source = mock(SparPriceSource.class);
        when(source.fetch(anyString(), anyString())).thenAnswer(inv -> {
            clock.advance(Duration.ofHours(1));
            return new SparPriceResponse.NoPrice(inv.getArgument(0), 900);
        });
        SparIngestionProperties properties = new SparIngestionProperties(Duration.ZERO, 0, MIN_PRICED_PERCENT);
        SparPriceIngestionService runner = new SparPriceIngestionService(new SparPriceFetchService(source, properties, clock), properties,
                writer, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                mock(HeartbeatClient.class), clock);

        runner.run();

        assertThat(jdbc.queryForList("SELECT DISTINCT observed_on FROM price_observation", LocalDate.class))
                .containsExactly(LocalDate.of(2026, 12, 13));
        assertThat(observationCount()).isEqualTo(4);
    }

    private static final class MovableClock extends Clock {
        private Instant now;
        private final ZoneId zone;

        MovableClock(Instant now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MovableClock(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    // ------------------------------------------------------------------------------------ budget floor

    @Test
    void aReadingEqualToTheFloorIsNotBelowIt() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", 500));
        }

        UUID runId = runner(500).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("min_remaining_requests")).isEqualTo(500);
        assertThat(spar.getAllServeEvents()).hasSize(4);
    }

    @Test
    void aReadingOneBelowTheFloorStopsAfterThatArticleWritesItAndFails() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, noPrice(500));
        }

        UUID runId = runner(501).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("501");
        assertThat(run.get("items_seen")).isEqualTo(1);
        assertThat(run.get("items_written")).isEqualTo(1);
        assertThat(run.get("min_remaining_requests")).isEqualTo(500);
        assertThat(spar.getAllServeEvents()).hasSize(1);
        assertThat(observationCount()).isEqualTo(1);
    }

    @Test
    void aZeroReadingStopsTheRunLikeAnyOtherReadingBelowTheFloor() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", 0));
        }

        UUID runId = runner(1).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("min_remaining_requests")).isEqualTo(0);
        assertThat(spar.getAllServeEvents()).hasSize(1);
    }

    @Test
    void aMissingBudgetHeaderNeverTripsTheFloorAndLeavesTheMinimumNull() {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, priced(a, "1.59", null));
        }

        UUID runId = runner(1_000_000).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("min_remaining_requests")).isNull();
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(observationCount()).isEqualTo(4);
    }

    @Test
    void theLowestReadingNotTheLastOneIsRecorded() {
        stub(A1, noPrice(300));
        stub(A2, noPrice(900));
        stub(A3, noPrice(800));
        stub(A4, noPrice(950));

        UUID runId = runner(0).run();

        assertThat(runRow(runId).get("min_remaining_requests")).isEqualTo(300);
    }

    @ParameterizedTest
    @ValueSource(strings = {"serverError", "forbidden", "notFoundWithoutCode", "unparseable"})
    void aLowReadingOnAFailedResponseStillTripsTheFloor(String outcome) {
        ResponseDefinitionBuilder failing = switch (outcome) {
            case "serverError" -> aResponse().withStatus(500);
            case "forbidden" -> aResponse().withStatus(403);
            case "notFoundWithoutCode" -> aResponse().withStatus(404).withBody("<html>Cloudflare</html>");
            case "unparseable" -> ok("not json");
            default -> throw new IllegalArgumentException(outcome);
        };
        stub(A1, failing.withHeader("x-remaining-requests", "50"));
        for (String a : List.of(A2, A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(100).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("below the floor of 100");
        assertThat(run.get("min_remaining_requests")).isEqualTo(50);
        assertThat(run.get("items_seen")).isEqualTo(1);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(spar.getAllServeEvents()).hasSize(1);
    }

    @Test
    void aTooManyRequestsAnswerStopsTheRunEvenWithoutABudgetHeader() {
        stub(A1, noPrice(900));
        stub(A2, aResponse().withStatus(429));
        for (String a : List.of(A3, A4)) {
            stub(a, noPrice(900));
        }

        UUID runId = runner(0).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("429");
        assertThat(run.get("items_seen")).isEqualTo(2);
        assertThat(run.get("items_written")).isEqualTo(1);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(spar.getAllServeEvents()).hasSize(2);
        assertThat(observationCount()).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------ spacing

    @ParameterizedTest
    @ValueSource(strings = {"fail", "noPrice", "price"})
    void consecutiveRequestsAreSpacedByTheConfiguredDelayWhateverTheOutcome(String outcome) {
        for (String a : List.of(A1, A2, A3, A4)) {
            stub(a, switch (outcome) {
                case "fail" -> aResponse().withStatus(500);
                case "noPrice" -> noPrice(900);
                default -> priced(a, "1.59", 900);
            });
        }
        SparPriceIngestionService runner = runnerOver(sourceOver(wireMockClient(spar.baseUrl() + ROUTE)), writer,
                Duration.ofMillis(300), 0);

        runner.run();

        List<Long> times = new ArrayList<>();
        spar.getAllServeEvents().forEach(e -> times.add(e.getRequest().getLoggedDate().getTime()));
        times.sort(Comparator.naturalOrder());
        assertThat(times).hasSize(4);
        for (int i = 1; i < times.size(); i++) {
            assertThat(times.get(i) - times.get(i - 1)).as("gap before request %d", i).isGreaterThanOrEqualTo(250L);
        }
    }

    // ------------------------------------------------------------------------------------ safety nets

    @Test
    void aRunWithoutFetchesNeverCallsTheWriterWithRowsItDidNotObserve() {
        jdbc.execute("DELETE FROM retailer_product");
        PriceObservationWriter fake = mock(PriceObservationWriter.class);

        UUID runId = runner(0, fake).run();

        assertThat(runRow(runId).get("items_written")).isEqualTo(0);
        verify(fake, never()).write(argThat((List<PriceObservationDto> batch) -> !batch.isEmpty()));
    }
}
