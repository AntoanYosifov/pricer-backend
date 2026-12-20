package com.antdevrealm.pricer_backend.ingestion.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatProperties;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.spar.SparApiProperties;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceHttpClient;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceParser;
import com.antdevrealm.pricer_backend.ingestion.spar.SparPriceSource;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Adversarial contract tests for issue #39 (volume-drop check, stop rules on the last listing), written from the
 * issue, CLAUDE.md, docs/ingestion.md and the public constructor signatures only. Truncate, not rollback: the runner
 * commits its own transactions. Fifteen listings, so that "12 of 15 passes, 11 fails" is tested literally.
 */
@IntegrationTest
class SparPriceIngestionServiceDropCheckContractTest {

    private static final int LISTINGS = 15;
    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String OUTLET = "8999";
    private static final String PRICE = "7.31";
    private static final String SECRET = "drop-check-secret";
    private static final String CHECK = "/" + SECRET;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T05:30:00Z"), ZoneId.of("Europe/Vienna"));

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @RegisterExtension
    static WireMockExtension monitor = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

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

    @BeforeEach
    void seed() {
        truncate();
        UUID retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '" + OUTLET + "', 'national', true) RETURNING id", retailer);
        UUID category = id("INSERT INTO category (slug) VALUES ('c') RETURNING id");
        for (int i = 1; i <= LISTINGS; i++) {
            UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, 'p', ?, 'WEIGHT') RETURNING id",
                    "p" + i, category);
            id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, ?, 'https://example.org/p') RETURNING id",
                    retailer, product, article(i));
        }
        monitor.stubFor(post(com.github.tomakehurst.wiremock.client.WireMock.anyUrl()).willReturn(ok()));
    }

    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private static String article(int number) {
        return String.format("20000%02d", number);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private SparPriceIngestionService runner(int minPercent, int floor, HeartbeatClient pinged) {
        SparApiProperties api = new SparApiProperties(spar.baseUrl() + ROUTE, "pricer-test", Duration.ofSeconds(1), Duration.ofSeconds(1));
        SparPriceSource source = new SparPriceSource(new SparPriceHttpClient(RestClient.builder(), api),
                new RawPayloadArchive(archiveRoot), new SparPriceParser(), CLOCK);
        SparIngestionProperties properties = new SparIngestionProperties(Duration.ZERO, floor, minPercent);
        return new SparPriceIngestionService(new SparPriceFetchService(source, properties, CLOCK), properties,
                writer, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                pinged, CLOCK);
    }

    private SparPriceIngestionService runner(int minPercent) {
        return runner(minPercent, 0, heartbeat);
    }

    private static void stub(int number, ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(article(number)))
                .withQueryParam("outlet", equalTo(OUTLET))
                .willReturn(response));
    }

    private static String noPriceBody() {
        try {
            return Files.readString(Path.of("src/test/resources/fixtures/spar/price-no-price-404.json"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseDefinitionBuilder priced(int number, Integer remaining) {
        ResponseDefinitionBuilder r = ok("{\"articleId\":\"" + article(number) + "\",\"calculatedPrice\":" + PRICE + "}");
        return remaining == null ? r : r.withHeader("x-remaining-requests", String.valueOf(remaining));
    }

    private static ResponseDefinitionBuilder noPrice() {
        return aResponse().withStatus(404).withBody(noPriceBody());
    }

    private static ResponseDefinitionBuilder broken() {
        return aResponse().withStatus(500);
    }

    /** Listings 1..priced get a price, then {@code unavailable} no-price answers, then {@code failed} server errors. */
    private static void stubOutcomes(int priced, int unavailable, int failed) {
        assertThat(priced + unavailable + failed).isEqualTo(LISTINGS);
        int number = 1;
        for (int i = 0; i < priced; i++) {
            stub(number++, priced(number - 1, 900));
        }
        for (int i = 0; i < unavailable; i++) {
            stub(number++, noPrice());
        }
        for (int i = 0; i < failed; i++) {
            stub(number++, broken());
        }
    }

    private Map<String, Object> runRow(UUID runId) {
        return jdbc.queryForMap("SELECT * FROM ingestion_run WHERE id = ?", runId);
    }

    private int observationCount() {
        return jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class);
    }

    private int fetchCount() {
        return spar.getAllServeEvents().size();
    }

    // ------------------------------------------------------------------------------------ the 80% limit

    @ParameterizedTest
    @CsvSource({"12, 3, 0", "12, 0, 3", "12, 2, 1", "15, 0, 0", "13, 1, 1"})
    void atOrAboveEightyPercentTheRunSucceeds(int priced, int unavailable, int failed) {
        stubOutcomes(priced, unavailable, failed);

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("error")).isNull();
        assertThat(run.get("items_seen")).isEqualTo(LISTINGS);
        assertThat(run.get("items_written")).isEqualTo(priced + unavailable);
        assertThat(run.get("items_failed")).isEqualTo(failed);
        assertThat(run.get("finished_at")).isNotNull();
        assertThat(fetchCount()).isEqualTo(LISTINGS);
    }

    @ParameterizedTest
    @CsvSource({"11, 4, 0", "11, 0, 4", "11, 1, 3", "11, 3, 1", "0, 15, 0", "0, 0, 15", "8, 7, 0"})
    void belowEightyPercentTheRunFailsAndKeepsEveryRowItWrote(int priced, int unavailable, int failed) {
        stubOutcomes(priced, unavailable, failed);

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error"))
                .contains("only " + priced + " of 15")
                .contains(unavailable + " unavailable")
                .contains(failed + " failed");
        assertThat(run.get("items_seen")).isEqualTo(LISTINGS);
        assertThat(run.get("items_written")).isEqualTo(priced + unavailable);
        assertThat(run.get("items_failed")).isEqualTo(failed);
        assertThat(run.get("finished_at")).isNotNull();
        assertThat(observationCount()).isEqualTo(priced + unavailable);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE status = 'OK'", Integer.class))
                .isEqualTo(priced);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE status = 'UNAVAILABLE'", Integer.class))
                .isEqualTo(unavailable);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run WHERE status = 'RUNNING'", Integer.class)).isZero();
    }

    @Test
    void theDropCheckFailureAndTheStoredErrorNeverCarryAPrice() {
        stubOutcomes(11, 1, 3);

        UUID runId = runner(80).run();

        assertThat((String) runRow(runId).get("error")).doesNotContain(PRICE).doesNotContain("7,31");
    }

    @ParameterizedTest
    @CsvSource({"100, 14, 1, false", "100, 15, 0, true", "1, 1, 14, true", "1, 0, 15, false", "50, 7, 8, false", "50, 8, 7, true"})
    void theConfiguredPercentageDecidesNotAHardCodedEighty(int minPercent, int priced, int unavailable, boolean passes) {
        stubOutcomes(priced, unavailable, 0);

        UUID runId = runner(minPercent).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo(passes ? "SUCCESS" : "FAILED");
        if (!passes) {
            assertThat((String) run.get("error")).contains("only " + priced + " of 15").contains(minPercent + "%");
        }
    }

    @Test
    void aFailedDropCheckRunDoesNotDeleteTheRowsOfAnEarlierGoodRunOfTheSameDay() {
        stubOutcomes(15, 0, 0);
        UUID good = runner(80).run();
        assertThat(runRow(good).get("status")).isEqualTo("SUCCESS");
        stubOutcomes(0, 15, 0);

        UUID bad = runner(80).run();

        assertThat(runRow(bad).get("status")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE status = 'OK'", Integer.class))
                .isEqualTo(15);
        assertThat(observationCount()).isEqualTo(15);
        assertThat(runRow(good).get("status")).isEqualTo("SUCCESS");
    }

    @Test
    void aGoodRunAfterAFailedOneTheSameDayEndsSuccessAndUpdatesInPlace() {
        stubOutcomes(10, 5, 0);
        assertThat(runRow(runner(80).run()).get("status")).isEqualTo("FAILED");
        stubOutcomes(15, 0, 0);

        UUID second = runner(80).run();

        assertThat(runRow(second).get("status")).isEqualTo("SUCCESS");
        assertThat(runRow(second).get("error")).isNull();
        assertThat(observationCount()).isEqualTo(15);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE status = 'OK'", Integer.class))
                .isEqualTo(15);
    }

    // ------------------------------------------------------------------------------------ no listings

    @Test
    void aRunWithNoListingsEndsFailedFetchesNothingAndPingsFail() {
        jdbc.execute("DELETE FROM retailer_product");

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).isNotBlank();
        assertThat(run.get("items_seen")).isEqualTo(0);
        assertThat(run.get("finished_at")).isNotNull();
        assertThat(fetchCount()).isZero();
        assertThat(observationCount()).isZero();
        verify(heartbeat).failed(eq(runId), any(), eq((String) run.get("error")));
        verify(heartbeat, never()).succeeded(any(), anyInt());
    }

    // ------------------------------------------------------------------------------------ heartbeat

    @Test
    void theFailPingCarriesTheSameReasonAsTheStoredErrorAndASuccessPingNeverGoesOut() {
        stubOutcomes(11, 1, 3);

        UUID runId = runner(80).run();

        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(heartbeat).failed(eq(runId), any(), reason.capture());
        assertThat(reason.getValue()).isEqualTo(runRow(runId).get("error"))
                .contains("11 of 15").contains("1 unavailable").contains("3 failed").doesNotContain(PRICE);
        verify(heartbeat, never()).succeeded(any(), anyInt());
    }

    @Test
    void aRunAtTheLimitPingsSuccessAndNeverFail() {
        stubOutcomes(12, 3, 0);

        UUID runId = runner(80).run();

        verify(heartbeat).succeeded(eq(runId), anyInt());
        verify(heartbeat, never()).failed(any(), any(), anyString());
    }

    @Test
    void theRealFailPingBodyNamesTheCountsAndHoldsNoPrice() {
        stubOutcomes(11, 4, 0);
        HeartbeatClient real = new HeartbeatClient(RestClient.builder(),
                new HeartbeatProperties(monitor.baseUrl() + CHECK, Duration.ofSeconds(1), Duration.ofSeconds(1)));

        runner(80, 0, real).run();

        List<String> failBodies = monitor.getAllServeEvents().stream()
                .filter(e -> e.getRequest().getUrl().equals(CHECK + "/fail"))
                .map(e -> e.getRequest().getBodyAsString()).toList();
        assertThat(failBodies).hasSize(1);
        assertThat(failBodies.get(0)).contains("11 of 15").contains("4 unavailable").doesNotContain(PRICE);
        assertThat(monitor.getAllServeEvents()).extracting(e -> e.getRequest().getUrl())
                .doesNotContain(CHECK);
    }

    // ------------------------------------------------------------------------------------ stop rules: 429

    @Test
    void tooManyRequestsWithListingsLeftFailsWithTheStopReasonAndKeepsTheRowsAlreadyFetched() {
        stubOutcomes(15, 0, 0);
        stub(5, aResponse().withStatus(429));

        UUID runId = runner(1).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("429").doesNotContain("below the minimum");
        assertThat(run.get("items_seen")).isEqualTo(5);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("items_written")).isEqualTo(4);
        assertThat(observationCount()).isEqualTo(4);
        assertThat(fetchCount()).isEqualTo(5);
        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(article(6))));
    }

    @Test
    void tooManyRequestsOnTheSecondToLastListingStillStopsEvenWhenEveryFetchedListingWasPriced() {
        stubOutcomes(15, 0, 0);
        stub(14, aResponse().withStatus(429));

        UUID runId = runner(1).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("429");
        assertThat(run.get("items_seen")).isEqualTo(14);
        assertThat(observationCount()).isEqualTo(13);
        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(article(15))));
    }

    @Test
    void tooManyRequestsOnTheLastListingDoesNotStopTheRunAndTheDropCheckDecidesSuccess() {
        stubOutcomes(15, 0, 0);
        stub(15, aResponse().withStatus(429));

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("error")).isNull();
        assertThat(run.get("items_seen")).isEqualTo(LISTINGS);
        assertThat(run.get("items_failed")).isEqualTo(1);
        assertThat(run.get("items_written")).isEqualTo(14);
        assertThat(observationCount()).isEqualTo(14);
    }

    @Test
    void tooManyRequestsOnTheLastListingStillFailsOnTheDropCheckWhenCoverageIsTooLow() {
        stubOutcomes(11, 3, 1);
        stub(15, aResponse().withStatus(429));

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("only 11 of 15").contains("3 unavailable, 1 failed");
        assertThat(observationCount()).isEqualTo(14);
    }

    // ------------------------------------------------------------------------------------ stop rules: budget floor

    @Test
    void aBudgetReadingBelowTheFloorWithListingsLeftFailsWithTheStopReasonEvenAtFullCoverage() {
        stubOutcomes(15, 0, 0);
        stub(10, priced(10, 49));

        UUID runId = runner(80, 50, heartbeat).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("49").contains("50").doesNotContain("below the minimum");
        assertThat(run.get("items_seen")).isEqualTo(10);
        assertThat(run.get("items_written")).isEqualTo(10);
        assertThat(run.get("min_remaining_requests")).isEqualTo(49);
        assertThat(observationCount()).isEqualTo(10);
        assertThat(fetchCount()).isEqualTo(10);
    }

    @Test
    void aBudgetReadingBelowTheFloorOnTheSecondToLastListingStops() {
        stubOutcomes(15, 0, 0);
        stub(14, priced(14, 49));

        UUID runId = runner(80, 50, heartbeat).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("items_seen")).isEqualTo(14);
        assertThat(observationCount()).isEqualTo(14);
        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(article(15))));
    }

    @Test
    void aBudgetReadingBelowTheFloorOnTheLastListingOnlyWarnsAndTheDropCheckDecidesSuccess() {
        stubOutcomes(15, 0, 0);
        stub(15, priced(15, 49));
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        UUID runId;
        try {
            runId = runner(80, 50, heartbeat).run();
        } finally {
            root.detachAppender(appender);
        }

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("error")).isNull();
        assertThat(run.get("items_seen")).isEqualTo(LISTINGS);
        assertThat(run.get("items_written")).isEqualTo(LISTINGS);
        assertThat(run.get("min_remaining_requests")).isEqualTo(49);
        assertThat(observationCount()).isEqualTo(LISTINGS);
        List<String> warnings = new ArrayList<>();
        appender.list.stream().filter(e -> e.getLevel() == Level.WARN).forEach(e -> warnings.add(e.getFormattedMessage()));
        assertThat(warnings).anySatisfy(message -> assertThat(message).contains("49").contains("50"));
    }

    @Test
    void aBudgetReadingBelowTheFloorOnTheLastListingStillFailsOnTheDropCheckWhenCoverageIsTooLow() {
        stubOutcomes(10, 5, 0);
        stub(15, noPrice().withHeader("x-remaining-requests", "49"));

        UUID runId = runner(80, 50, heartbeat).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("only 10 of 15").contains("5 unavailable, 0 failed");
        assertThat(observationCount()).isEqualTo(LISTINGS);
    }

    @Test
    void aBudgetReadingEqualToTheFloorOnTheLastListingDoesNotWarn() {
        stubOutcomes(15, 0, 0);
        stub(15, priced(15, 50));
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            runner(80, 50, heartbeat).run();
        } finally {
            root.detachAppender(appender);
        }

        assertThat(appender.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage))
                .noneMatch(message -> message.contains("floor"));
    }

    @Test
    void aSingleListingThatGetsNoPriceFailsTheRun() {
        jdbc.execute("DELETE FROM retailer_product WHERE external_id <> '" + article(1) + "'");
        stub(1, noPrice());

        UUID runId = runner(80).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("only 0 of 1").contains("1 unavailable, 0 failed");
        assertThat(observationCount()).isEqualTo(1);
    }

    @Test
    void aSingleListingThatGetsAPriceSucceedsAtEveryPercentage() {
        jdbc.execute("DELETE FROM retailer_product WHERE external_id <> '" + article(1) + "'");
        stub(1, priced(1, 900));

        UUID runId = runner(100).run();

        assertThat(runRow(runId).get("status")).isEqualTo("SUCCESS");
    }
}
