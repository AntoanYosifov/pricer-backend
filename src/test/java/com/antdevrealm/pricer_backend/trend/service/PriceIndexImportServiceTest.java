package com.antdevrealm.pricer_backend.trend.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaResponse;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class PriceIndexImportServiceTest {

    @Autowired
    PriceIndexStore store;
    @Autowired
    ProductRepository productRepo;
    @Autowired
    JdbcTemplate jdbc;

    private final StatistikAustriaSource source = mock(StatistikAustriaSource.class);

    @BeforeEach
    void aFileUpToNovember() {
        when(source.fetch()).thenReturn(fileUpTo(YearMonth.of(2026, 11)));
    }

    private static StatistikAustriaResponse fileUpTo(YearMonth newest) {
        YearMonth october = YearMonth.of(2026, 10);
        YearMonth oldest = newest.isAfter(october) ? october : newest.minusMonths(1);
        return new StatistikAustriaResponse(List.of(new PriceIndexGroupDto("01152", "Butter")),
                Stream.iterate(oldest, month -> !month.isAfter(newest), month -> month.plusMonths(1))
                        .map(month -> new MonthlyIndexDto("01152", month, new BigDecimal("103"))).toList());
    }

    private void runAt(String instant) {
        Clock clock = Clock.fixed(Instant.parse(instant), ZoneId.of("Europe/Vienna"));
        new PriceIndexImportService(source, store, productRepo, clock).run();
    }

    @Test
    void anEmptyStoreIsFilled() {
        runAt("2026-12-31T09:00:00Z");

        assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 11));
    }

    @Test
    void nothingIsDownloadedWhileThePreviousMonthIsStored() {
        runAt("2026-12-18T09:00:00Z");
        runAt("2026-12-31T09:00:00Z");

        verify(source, times(1)).fetch();
    }

    @Test
    void inJanuaryDecemberOfTheYearBeforeIsDue() {
        runAt("2026-12-31T09:00:00Z");
        runAt("2027-01-02T09:00:00Z");
        assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 11));

        when(source.fetch()).thenReturn(fileUpTo(YearMonth.of(2026, 12)));
        runAt("2027-01-20T09:00:00Z");
        runAt("2027-01-21T09:00:00Z");

        assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 12));
        verify(source, times(3)).fetch();
    }

    @Test
    void aFailedDownloadKeepsTheStoredValuesAndIsLoggedAsAnError(CapturedOutput output) {
        runAt("2026-12-31T09:00:00Z");
        when(source.fetch()).thenThrow(new IllegalStateException("no network"));

        runAt("2027-01-20T09:00:00Z");

        assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 11));
        assertThat(output).contains("ERROR").contains("Price index import failed").contains("no network");
    }

    @Test
    void onlyTrackedProductsWithAnUnknownCodeAreNamedInAWarning(CapturedOutput output) {
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('c') RETURNING id)
                INSERT INTO product (slug, name, category_id, unit_type, price_index_code, removed_from_seed_at)
                SELECT slug, slug, c.id, 'WEIGHT', code, removed FROM c, (VALUES
                    ('known', '01152', NULL::timestamptz), ('typo', '01199', NULL), ('none', NULL, NULL),
                    ('gone', '01199', now())) AS p (slug, code, removed)""");

        runAt("2026-12-31T09:00:00Z");

        assertThat(output).contains("without values").contains("[typo]");
    }

    @Test
    void aCodeChangedAfterTheImportIsStillNamedInAWarning(CapturedOutput output) {
        runAt("2026-12-18T09:00:00Z");
        insertProducts("('typo', '01199', NULL::timestamptz)");

        runAt("2026-12-31T09:00:00Z");

        verify(source, times(1)).fetch();
        assertThat(output).contains("without values").contains("[typo]");
    }

    @Test
    void onlyAnOverdueMonthIsAWarning(CapturedOutput output) {
        runAt("2027-01-31T09:00:00Z");
        assertThat(output).doesNotContain("overdue");

        runAt("2027-02-01T09:00:00Z");
        assertThat(output).contains("WARN").contains("newest price index month is 2026-11").contains("overdue");
    }

    // ---- adversarial additions (qa-tester, issue #66) ----

    @ParameterizedTest
    @CsvSource({"2026-12-01T05:00:00Z, 2026-10", "2026-12-31T09:00:00Z, 2025-11", "2027-01-01T11:00:00Z, 2025-12"})
    void anythingOlderThanThePreviousMonthIsDownloadedAgain(String now, YearMonth newest) {
        when(source.fetch()).thenReturn(fileUpTo(newest));

        runAt(now);
        runAt(now);

        verify(source, times(2)).fetch();
    }

    @Test
    void aCodeIsMatchedExactlyNotByABroaderOrNarrowerGroup(CapturedOutput output) {
        insertProducts("('broader', '0115', NULL::timestamptz), ('narrower', '011520', NULL), ('exact', '01152', NULL)");

        runAt("2026-12-31T09:00:00Z");

        assertThat(output.getOut().lines().filter(line -> line.contains("without values")))
                .singleElement().asString()
                .contains("WARN").contains("broader").contains("narrower").doesNotContain("exact");
    }

    @Test
    void noWarningWhenEveryProductHasValuesOrNoCode(CapturedOutput output) {
        insertProducts("('known', '01152', NULL::timestamptz), ('none', NULL, NULL)");

        runAt("2026-12-31T09:00:00Z");

        assertThat(store.findNewestMonth()).isPresent();
        assertThat(output).doesNotContain("without values");
    }

    private void insertProducts(String slugCodeRemoved) {
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('c') RETURNING id)
                INSERT INTO product (slug, name, category_id, unit_type, price_index_code, removed_from_seed_at)
                SELECT slug, slug, c.id, 'WEIGHT', code, removed FROM c, (VALUES %s) AS p (slug, code, removed)"""
                .formatted(slugCodeRemoved));
    }

    @Test
    void anImportNeverTouchesPricesOrIngestionRuns() {
        insertProducts("('butter', '01152', NULL::timestamptz)");
        jdbc.execute("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://www.spar.at')");
        jdbc.execute("""
                INSERT INTO outlet (retailer_id, external_code, name, is_default)
                SELECT id, '8999', 'national', true FROM retailer""");
        jdbc.execute("""
                INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                SELECT r.id, p.id, '1', 'https://www.spar.at/x' FROM retailer r, product p""");
        jdbc.execute("""
                INSERT INTO ingestion_run (retailer_id, kind, status, started_at)
                SELECT id, 'PRICE', 'SUCCESS', now() FROM retailer""");
        jdbc.execute("""
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT rp.id, o.id, DATE '2026-12-31', now(), 'OK', 1.79 FROM retailer_product rp, outlet o""");
        // ctid moves on every UPDATE, even one that writes the same values.
        String prices = "SELECT ctid::text AS place, * FROM price_observation";
        String runs = "SELECT ctid::text AS place, * FROM ingestion_run";
        var pricesBefore = jdbc.queryForList(prices);
        var runsBefore = jdbc.queryForList(runs);

        runAt("2026-12-31T09:00:00Z");

        assertThat(store.findNewestMonth()).isPresent();
        assertThat(jdbc.queryForList(prices)).hasSize(1).isEqualTo(pricesBefore);
        assertThat(jdbc.queryForList(runs)).hasSize(1).isEqualTo(runsBefore);
    }

    private static Stream<Arguments> filesTheDatabaseMustNotTake() {
        YearMonth november = YearMonth.of(2026, 11);
        YearMonth december = YearMonth.of(2026, 12);
        PriceIndexGroupDto butter = new PriceIndexGroupDto("01152", "Butter");
        MonthlyIndexDto good = new MonthlyIndexDto("01152", november, new BigDecimal("9"));
        MonthlyIndexDto october = new MonthlyIndexDto("01152", YearMonth.of(2026, 10), new BigDecimal("9"));
        return Stream.of(
                arguments("fewer values than stored", new StatistikAustriaResponse(List.of(butter), List.of(good))),
                arguments("a zero value", new StatistikAustriaResponse(List.of(butter),
                        List.of(october, good, new MonthlyIndexDto("01152", december, BigDecimal.ZERO)))),
                arguments("one month twice", new StatistikAustriaResponse(List.of(butter), List.of(october, good, good))),
                arguments("a value too large for the column", new StatistikAustriaResponse(List.of(butter),
                        List.of(october, good, new MonthlyIndexDto("01152", december, new BigDecimal("100000"))))));
    }

    // Without the test's transaction, so that the store's own rollback is what keeps the old values.
    @ParameterizedTest(name = "{0}")
    @MethodSource("filesTheDatabaseMustNotTake")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void aRejectedFileIsLoggedKeepsTheOldValuesAndIsTriedAgain(String problem, StatistikAustriaResponse rejected,
                                                              CapturedOutput output) {
        String stored = "SELECT month || ' ' || index_value FROM price_index ORDER BY month";
        jdbc.execute("TRUNCATE price_index, price_index_group");
        try {
            runAt("2026-12-31T09:00:00Z");
            List<String> before = jdbc.queryForList(stored, String.class);
            when(source.fetch()).thenReturn(rejected);

            assertThatCode(() -> runAt("2027-01-20T09:00:00Z")).doesNotThrowAnyException();

            assertThat(jdbc.queryForList(stored, String.class)).hasSize(2).isEqualTo(before);
            assertThat(output.getOut().lines().filter(line -> line.contains("Price index import failed")))
                    .singleElement().asString().contains("ERROR");

            when(source.fetch()).thenReturn(fileUpTo(YearMonth.of(2026, 12)));
            runAt("2027-01-21T09:00:00Z");

            assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 12));
        } finally {
            jdbc.execute("TRUNCATE price_index, price_index_group");
        }
    }
}
