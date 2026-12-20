package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatClient;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Truncate, not rollback: the runner commits its own transactions.
@IntegrationTest
class SparPriceIngestionServiceTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String OUTLET = "8999";
    private static final String GARBAGE = "1111111";
    private static final String BUTTER = "2020001016297";
    private static final String WATER = "2020005350939";
    private static final String BANANAS = "6942526";
    // 23:30 UTC is already the next day in Vienna: observed_on must follow the Clock's zone.
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T23:30:00Z"), ZoneId.of("Europe/Vienna"));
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

    UUID retailer;

    @BeforeEach
    void seed() {
        truncate();
        retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '" + OUTLET + "', 'national', true) RETURNING id", retailer);
        id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '6402', 'Graz', false) RETURNING id", retailer);
        UUID category = id("INSERT INTO category (slug) VALUES ('c') RETURNING id");
        for (String articleId : List.of(GARBAGE, BUTTER, WATER, BANANAS)) {
            UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, 'p', ?, 'WEIGHT') RETURNING id",
                    "p" + articleId, category);
            id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, ?, 'https://example.org/p') RETURNING id",
                    retailer, product, articleId);
        }
    }

    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private SparPriceIngestionService runner(int floor) {
        return runner(floor, writer);
    }

    private SparPriceIngestionService runner(int floor, PriceObservationWriter writer) {
        return runner(floor, writer, 1);
    }

    private SparPriceIngestionService runner(int floor, PriceObservationWriter writer, int minPricedPercent) {
        SparApiProperties api = new SparApiProperties(spar.baseUrl() + ROUTE, "pricer-test", Duration.ofSeconds(1), Duration.ofSeconds(1));
        SparPriceSource source = new SparPriceSource(new SparPriceHttpClient(RestClient.builder(), api),
                new RawPayloadArchive(archiveRoot), new SparPriceParser(), CLOCK);
        SparIngestionProperties properties = new SparIngestionProperties(Duration.ZERO, floor, minPricedPercent);
        return new SparPriceIngestionService(new SparPriceFetchService(source, properties, CLOCK), properties,
                writer, retailerRepo, outletRepo, retailerProductRepo, ingestionRunRepo, transactionManager,
                mock(HeartbeatClient.class), CLOCK);
    }

    private SparPriceIngestionService runner() {
        return runner(0);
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

    private static ResponseDefinitionBuilder price(String fixture, int remaining) {
        return ok(fixture(fixture)).withHeader("x-remaining-requests", String.valueOf(remaining));
    }

    private static ResponseDefinitionBuilder noPrice(int remaining) {
        return aResponse().withStatus(404).withBody(fixture("price-no-price-404.json"))
                .withHeader("x-remaining-requests", String.valueOf(remaining));
    }

    private void stubMixed() {
        stub(GARBAGE, ok("<html>not json</html>"));
        stub(BUTTER, price("price-butter-2020001016297.json", 900));
        stub(WATER, aResponse().withStatus(500));
        stub(BANANAS, noPrice(880));
    }

    private Map<String, Object> runRow(UUID id) {
        return jdbc.queryForMap("SELECT * FROM ingestion_run WHERE id = ?", id);
    }

    private List<Map<String, Object>> observations() {
        return jdbc.queryForList("""
                SELECT rp.external_id, o.external_code, po.status, po.price, po.observed_on, po.fetched_at,
                       po.ingestion_run_id, po.source_price_date, po.on_promotion
                FROM price_observation po
                JOIN retailer_product rp ON rp.id = po.retailer_product_id
                JOIN outlet o ON o.id = po.outlet_id
                ORDER BY rp.external_id""");
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    @Test
    void mixedRunWritesPricesAndUnavailableRowsCountsTheRestAndSucceeds() {
        stubMixed();

        UUID runId = runner().run();

        List<Map<String, Object>> rows = observations();
        assertThat(rows).hasSize(2);
        Map<String, Object> butter = rows.get(0);
        assertThat(butter.get("external_id")).isEqualTo(BUTTER);
        assertThat(butter.get("external_code")).isEqualTo(OUTLET);
        assertThat(butter.get("status")).isEqualTo("OK");
        assertThat((BigDecimal) butter.get("price")).isEqualByComparingTo("1.59");
        assertThat(butter.get("observed_on")).isEqualTo(java.sql.Date.valueOf(DAY));
        assertThat(butter.get("ingestion_run_id")).isEqualTo(runId);
        assertThat(butter.get("source_price_date")).isNotEqualTo(java.sql.Date.valueOf(DAY));

        Map<String, Object> bananas = rows.get(1);
        assertThat(bananas.get("external_id")).isEqualTo(BANANAS);
        assertThat(bananas.get("status")).isEqualTo("UNAVAILABLE");
        assertThat(bananas.get("price")).isNull();
        assertThat(bananas.get("source_price_date")).isNull();
        assertThat(bananas.get("on_promotion")).isNull();
        assertThat(bananas.get("observed_on")).isEqualTo(java.sql.Date.valueOf(DAY));

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("SUCCESS");
        assertThat(run.get("kind")).isEqualTo("PRICE");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isEqualTo(2);
        assertThat(run.get("items_failed")).isEqualTo(2);
        assertThat(run.get("warnings")).isEqualTo(0);
        assertThat(run.get("min_remaining_requests")).isEqualTo(880);
        assertThat(run.get("error")).isNull();
        assertThat(run.get("finished_at")).isNotNull();
    }

    @Test
    void noPriceBodyIsArchivedUnderTheRunDay() {
        stubMixed();

        runner().run();

        assertThat(archiveRoot.resolve("spar/price/" + DAY + "/" + OUTLET + "/" + BANANAS + ".no-price.json"))
                .hasContent(fixture("price-no-price-404.json"));
    }

    @Test
    void runWhereEveryArticleFailsIsFailedWithAnError() {
        for (String articleId : List.of(GARBAGE, BUTTER, WATER, BANANAS)) {
            stub(articleId, aResponse().withStatus(403));
        }

        UUID runId = runner().run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("only 0 of 4 listings priced").contains("0 unavailable, 4 failed");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isEqualTo(0);
        assertThat(run.get("items_failed")).isEqualTo(4);
        assertThat(observations()).isEmpty();
    }

    @Test
    void failingBatchLeavesNoObservationAndTheRunEndsFailed() {
        stubMixed();
        PriceObservationWriter failing = mock(PriceObservationWriter.class);
        when(failing.write(anyList())).thenThrow(new DataIntegrityViolationException("batch refused"));

        UUID runId = runner(0, failing).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("DataIntegrityViolationException").contains("batch refused");
        assertThat(run.get("items_seen")).isEqualTo(4);
        assertThat(run.get("items_written")).isNull();
        assertThat(run.get("items_failed")).isEqualTo(2);
        assertThat(run.get("min_remaining_requests")).isEqualTo(880);
        assertThat(observations()).isEmpty();
    }

    @Test
    void budgetBelowTheFloorStopsFetchingWritesWhatItHasAndFails() {
        stubMixed();

        UUID runId = runner(901).run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat((String) run.get("error")).contains("below the floor of 901").contains("stopped after 2 of 4");
        assertThat(run.get("items_seen")).isEqualTo(2);
        assertThat(run.get("items_written")).isEqualTo(1);
        assertThat(run.get("min_remaining_requests")).isEqualTo(900);
        assertThat(observations()).extracting(r -> r.get("external_id")).containsExactly(BUTTER);
        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(WATER)));
        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(BANANAS)));
    }

    @Test
    void runWithTooFewPricesFailsWithTheCountsAndKeepsItsRows() {
        stub(GARBAGE, price("price-butter-2020001016297.json", 900));
        stub(BUTTER, price("price-butter-2020001016297.json", 900));
        stub(WATER, aResponse().withStatus(500));
        stub(BANANAS, noPrice(880));

        Map<String, Object> passed = runRow(runner(0, writer, 25).run());
        Map<String, Object> failed = runRow(runner(0, writer, 80).run());

        assertThat(passed.get("status")).isEqualTo("SUCCESS");
        assertThat(failed.get("status")).isEqualTo("FAILED");
        assertThat((String) failed.get("error")).contains("80%").contains("1 unavailable");
        assertThat(failed.get("items_written")).isEqualTo(observations().size());
        assertThat(observations()).extracting(r -> r.get("ingestion_run_id")).containsOnly(failed.get("id"));
    }

    @Test
    void secondRunTheSameDayUpdatesTheRowsInsteadOfAddingNewOnes() {
        stubMixed();
        runner().run();
        stub(BUTTER, ok(fixture("price-butter-2020001016297.json").replace("1.59", "1.79")));

        UUID second = runner().run();

        List<Map<String, Object>> rows = observations();
        assertThat(rows).hasSize(2);
        assertThat((BigDecimal) rows.get(0).get("price")).isEqualByComparingTo("1.79");
        assertThat(rows).allSatisfy(r -> assertThat(r.get("ingestion_run_id")).isEqualTo(second));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run", Integer.class)).isEqualTo(2);
    }

    @Test
    void retailerWithoutListingsFailsWithZeroCounts() {
        jdbc.execute("DELETE FROM retailer_product");

        UUID runId = runner().run();

        Map<String, Object> run = runRow(runId);
        assertThat(run.get("status")).isEqualTo("FAILED");
        assertThat(run.get("error")).isEqualTo("no listings to fetch");
        assertThat(run.get("items_seen")).isEqualTo(0);
        assertThat(run.get("items_written")).isEqualTo(0);
        assertThat(spar.getAllServeEvents()).isEmpty();
    }

    @Test
    void missingRetailerFailsBeforeAnyRunRowOrRequest() {
        truncate();

        assertThatIllegalStateException().isThrownBy(() -> runner().run()).withMessageContaining("spar");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ingestion_run", Integer.class)).isZero();
        assertThat(spar.getAllServeEvents()).isEmpty();
    }

    @Test
    void onlyTheDefaultOutletIsFetched() {
        stubMixed();

        runner().run();

        spar.verify(0, getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("outlet", equalTo("6402")));
        assertThat(observations()).allSatisfy(r -> assertThat(r.get("external_code")).isEqualTo(OUTLET));
    }
}
