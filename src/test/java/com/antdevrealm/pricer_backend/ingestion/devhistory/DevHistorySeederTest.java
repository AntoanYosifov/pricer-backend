package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.PricerBackendApplication;
import com.antdevrealm.pricer_backend.badge.BadgeEvaluator;
import com.antdevrealm.pricer_backend.badge.BadgeResult;
import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.heartbeat.HeartbeatProperties;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.run.SparPriceSchedule;
import com.antdevrealm.pricer_backend.trend.run.PriceIndexSchedule;
import com.jayway.jsonpath.JsonPath;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.core.env.Environment;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Starts the app as a developer does, with the real seed file and the switches of a live setup turned on. It has its
 * own container because the seeder only accepts a database with the dev name.
 */
@SpringBootTest(properties = {
        "PRICER_SPAR_INGESTION_ENABLED=true",
        "PRICER_PRICE_INDEX_ENABLED=true",
        "SPAR_PRICE_URL=http://localhost:1/price",
        "PRICER_HEARTBEAT_URL=http://localhost:1/ping"})
@ActiveProfiles("dev")
class DevHistorySeederTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class DevContainer {

        @Bean
        @ServiceConnection
        PostgreSQLContainer devPostgresContainer() {
            return new PostgreSQLContainer("postgres:17-alpine").withDatabaseName(DevDatabase.NAME);
        }
    }

    @Autowired
    ApplicationContext context;
    @Autowired
    Environment environment;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RetailerRepository retailerRepo;
    @Autowired
    IngestionRunRepository ingestionRunRepo;
    @Autowired
    PriceObservationWriter writer;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    Clock clock;
    @Autowired
    DevHistorySeeder seeder;
    @Autowired
    PostgreSQLContainer devPostgresContainer;

    @BeforeEach
    void seedForToday() {
        seeder.run(null);
    }

    @Test
    void theDevProfileUsesItsOwnDatabaseAndMakesNoLiveCalls() {
        assertThat(environment.getProperty("spring.datasource.url"))
                .isEqualTo("jdbc:postgresql://localhost:5433/pricer_dev");
        assertThat(context.getBeansOfType(SparPriceSchedule.class)).isEmpty();
        assertThat(environment.getProperty("spar.api.price-url")).isEmpty();
        assertThat(context.getBean(HeartbeatProperties.class).url()).isEmpty();
    }

    @Test
    void theRealSeedFileShowsEveryBadgeType() {
        Map<String, BadgeResult> badges = badgesBySlug();

        assertThat(badges).hasSize(count("product"));
        assertThat(badges.values().stream().map(BadgeResult::badgeType).collect(Collectors.toSet()))
                .isEqualTo(EnumSet.allOf(BadgeType.class));
        assertThat(badges.get(DevPriceHistory.RAISED_THEN_REDUCED).badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    /** Issue #53: the proof is what the endpoint answers, not only what the evaluator says about the rows. */
    @Test
    void theEndpointShowsEveryBadgeType() throws Exception {
        String body = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context).build()
                .perform(get("/api/products?size=100"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> badgeTypes = JsonPath.read(body, "$.products[*].stores[*].badge.type");

        assertThat(badgeTypes).contains(Arrays.stream(BadgeType.values()).map(Enum::name).toArray(String[]::new));
    }

    @Test
    void theNationalTrendIsInventedForEveryFoodGroupExceptOne() {
        String lastMonth = YearMonth.now(clock).minusMonths(1).toString();

        assertThat(jdbc.queryForList("""
                SELECT to_char(max(i.month), 'YYYY-MM') FROM price_index_group g
                LEFT JOIN price_index i ON i.price_index_group_id = g.id
                WHERE g.code IN (SELECT price_index_code FROM product) GROUP BY g.id""", String.class))
                .hasSize(jdbc.queryForObject("SELECT count(DISTINCT price_index_code) FROM product", Integer.class))
                .containsOnly(lastMonth, null).containsOnlyOnce((String) null);
        assertThat(context.getBeansOfType(PriceIndexSchedule.class)).isEmpty();
    }

    // ---- adversarial additions (qa-tester, issue #67) ----

    @Test
    void theTrendEndpointShowsATrendForEveryProductExceptThoseOfOneGroup() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context).build();
        String lastMonth = YearMonth.now(clock).minusMonths(1).toString();
        Set<String> codesWithoutTrend = new HashSet<>();
        int withTrend = 0;

        for (Map<String, Object> product : jdbc.queryForList("SELECT slug, price_index_code FROM product")) {
            String slug = (String) product.get("slug");
            String body = mockMvc.perform(get("/api/products/{slug}/national-trend", slug))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            if (JsonPath.read(body, "$.group") == null) {
                codesWithoutTrend.add((String) product.get("price_index_code"));
                assertThat(JsonPath.<List<Object>>read(body, "$.months")).as(slug).isEmpty();
            } else {
                withTrend++;
                assertThat(JsonPath.<String>read(body, "$.group.code")).as(slug)
                        .isEqualTo(product.get("price_index_code"));
                assertThat(JsonPath.<String>read(body, "$.latestMonth")).as(slug).isEqualTo(lastMonth);
                assertThat(JsonPath.<Object>read(body, "$.percentVsYearAgo")).as(slug).isNotNull();
            }
        }

        assertThat(codesWithoutTrend).hasSize(1).doesNotContainNull();
        assertThat(withTrend).isPositive();
    }

    @Test
    void theFirstStartOnAnEmptyDatabaseInventsTheTrendToo() {
        List<String> invented = trend();
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, "
                + "price_observation, price_index, price_index_group");

        startDevApp(DevDatabase.NAME).close();

        assertThat(invented).isNotEmpty();
        assertThat(trend()).isEqualTo(invented);
    }

    private List<String> trend() {
        return jdbc.queryForList("""
                SELECT g.code || ' ' || i.month || ' ' || i.index_value
                FROM price_index_group g JOIN price_index i ON i.price_index_group_id = g.id
                ORDER BY g.code, i.month""", String.class);
    }

    @Test
    void someOrdinaryProductsHavePastPromotionsAndSomeHaveUnavailableDays() {
        LocalDate weekAgo = LocalDate.now(clock).minusDays(7);

        assertThat(jdbc.queryForObject("SELECT count(DISTINCT retailer_product_id) FROM price_observation "
                + "WHERE on_promotion AND observed_on < ?", Integer.class, weekAgo)).isGreaterThan(1);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT retailer_product_id) FROM price_observation "
                + "WHERE status = 'UNAVAILABLE' AND observed_on < ?", Integer.class, weekAgo)).isGreaterThan(1);
    }

    @Test
    void theRunIsRecordedAsFinishedWithItsCounts() {
        Map<String, Object> run = jdbc.queryForMap("SELECT * FROM ingestion_run");

        assertThat(run).containsEntry("status", "SUCCESS")
                .containsEntry("kind", "PRICE")
                .containsEntry("items_failed", 0)
                .containsEntry("warnings", 0)
                .containsEntry("items_seen", count("price_observation"))
                .containsEntry("items_written", count("price_observation"));
        assertThat(run.get("finished_at")).isNotNull();
    }

    @Test
    void onlyAPromotionAndAClaimedReductionSetTheirFlags() {
        assertThat(jdbc.queryForList("""
                SELECT * FROM price_observation WHERE status = 'OK' AND (
                    has_promotion_price IS DISTINCT FROM on_promotion
                    OR price_reduced IS DISTINCT FROM (price_reduced_since IS NOT NULL)
                    OR price_reduction_reason IS DISTINCT FROM
                        CASE WHEN price_reduced_since IS NOT NULL THEN 'PREISGESENKT' END
                    OR everyday_low_price IS DISTINCT FROM false
                    OR multibuy_discount IS DISTINCT FROM false
                    OR percentage_discount IS DISTINCT FROM false
                    OR app_voucher IS DISTINCT FROM false
                    OR source_price_date IS DISTINCT FROM observed_on)""")).isEmpty();
    }

    @Test
    void everyDayWasFetchedAtTheDailyRunOfThatDay() {
        assertThat(jdbc.queryForList("SELECT * FROM price_observation WHERE fetched_at IS DISTINCT FROM "
                + "(observed_on + TIME '06:30') AT TIME ZONE 'Europe/Vienna'")).isEmpty();
    }

    @Test
    void theProductsAreLoadedBeforeTheirHistoryByDeclaredOrder() {
        int seedOrder = OrderUtils.getOrder(context.getType("seedRunner"), Ordered.LOWEST_PRECEDENCE);
        int historyOrder = OrderUtils.getOrder(DevHistorySeeder.class, Ordered.LOWEST_PRECEDENCE);

        assertThat(seedOrder).isLessThan(historyOrder);
    }

    /** Only this seeder checks the database's name, so nothing else may delete before it has. */
    @Test
    void theInventedTrendWaitsUntilTheDatabaseIsChecked() {
        int historyOrder = OrderUtils.getOrder(DevHistorySeeder.class, Ordered.LOWEST_PRECEDENCE);
        int trendOrder = OrderUtils.getOrder(context.getType("devTrendSeeder"), Ordered.LOWEST_PRECEDENCE);

        assertThat(historyOrder).isLessThan(trendOrder);
    }

    @Test
    void anotherStartOnTheSameDayGivesTheSameHistory() {
        List<Map<String, Object>> before = history();

        seeder.run(null);

        assertThat(history()).isEqualTo(before);
        assertThat(count("ingestion_run")).isOne();
    }

    @Test
    void aStartOnALaterDayReplacesTheHistorySoTheExamplesStillFit() {
        Clock laterClock = Clock.offset(clock, Duration.ofDays(20));
        DevHistorySeeder laterSeeder =
                new DevHistorySeeder(jdbc, retailerRepo, ingestionRunRepo, writer, laterClock);

        transactions.executeWithoutResult(status -> laterSeeder.run(null));

        LocalDate laterToday = LocalDate.now(laterClock);
        assertThat(jdbc.queryForObject("SELECT min(observed_on) FROM price_observation", LocalDate.class))
                .isEqualTo(laterToday.minusDays(89));
        assertThat(jdbc.queryForObject("SELECT max(observed_on) FROM price_observation", LocalDate.class))
                .isEqualTo(laterToday);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation o "
                        + "JOIN retailer_product rp ON rp.id = o.retailer_product_id "
                        + "JOIN product p ON p.id = rp.product_id WHERE p.slug = ?", Integer.class,
                DevPriceHistory.STILL_LEARNING)).isLessThan(14);
    }

    // ---- adversarial additions (qa-tester, issue #50) ----

    @Test
    void everySeedProductHasTheLast90DaysExceptTheOneStillBeingLearnt() throws IOException {
        LocalDate today = LocalDate.now(clock);

        List<Map<String, Object>> products = jdbc.queryForList("""
                SELECT p.slug, count(o.id) AS days, min(o.observed_on) AS first, max(o.observed_on) AS last
                FROM product p
                LEFT JOIN retailer_product rp ON rp.product_id = p.id
                LEFT JOIN price_observation o ON o.retailer_product_id = rp.id
                GROUP BY p.slug""");

        assertThat(products).extracting(product -> (String) product.get("slug"))
                .containsExactlyInAnyOrderElementsOf(DevPriceHistoryTest.seedSlugs());
        assertThat(products).allSatisfy(product -> {
            assertThat(product.get("last")).isEqualTo(Date.valueOf(today));
            if (product.get("slug").equals(DevPriceHistory.STILL_LEARNING)) {
                assertThat((Long) product.get("days")).isBetween(1L, 13L);
            } else {
                assertThat((Long) product.get("days")).as((String) product.get("slug")).isEqualTo(90L);
                assertThat(product.get("first")).isEqualTo(Date.valueOf(today.minusDays(89)));
            }
        });
    }

    @Test
    void theDatabaseHoldsExactlyTheInventedDaysAtTheDefaultOutlet() throws IOException {
        LocalDate today = LocalDate.now(clock);

        for (String slug : DevPriceHistoryTest.seedSlugs()) {
            List<StoredDay> stored = jdbc.query("""
                    SELECT o.observed_on, o.status, o.price, o.regular_price, o.on_promotion, o.price_reduced_since
                    FROM price_observation o
                    JOIN outlet t ON t.id = o.outlet_id AND t.is_default
                    JOIN retailer_product rp ON rp.id = o.retailer_product_id AND rp.retailer_id = t.retailer_id
                    JOIN product p ON p.id = rp.product_id
                    WHERE p.slug = ?""", (row, rowNumber) -> new StoredDay(
                    row.getObject("observed_on", LocalDate.class), row.getString("status"),
                    cents(row.getBigDecimal("price")), cents(row.getBigDecimal("regular_price")),
                    row.getObject("on_promotion", Boolean.class),
                    row.getObject("price_reduced_since", LocalDate.class)), slug);
            List<StoredDay> invented = DevPriceHistory.of(slug, today).stream()
                    .map(day -> new StoredDay(day.date(), day.price() == null ? "UNAVAILABLE" : "OK",
                            cents(day.price()), cents(day.regularPrice()), day.onPromotion(), day.priceReducedSince()))
                    .toList();

            assertThat(stored).as(slug).extracting(StoredDay::date)
                    .containsExactlyInAnyOrderElementsOf(invented.stream().map(StoredDay::date).toList());
            Map<LocalDate, StoredDay> storedByDate = stored.stream()
                    .collect(Collectors.toMap(StoredDay::date, Function.identity()));
            assertThat(invented).allSatisfy(day -> {
                StoredDay row = storedByDate.get(day.date());
                assertThat(row.status()).as("%s status %s", slug, day.date()).isEqualTo(day.status());
                assertThat(row.price()).as("%s price %s", slug, day.date()).isEqualTo(day.price());
                assertThat(row.regularPrice()).as("%s regular %s", slug, day.date()).isEqualTo(day.regularPrice());
                assertThat(row.priceReducedSince()).as("%s since %s", slug, day.date())
                        .isEqualTo(day.priceReducedSince());
            });
        }
    }

    /** A day without a price has no flags to report, so the column stays NULL there. */
    @Test
    void thePromotionFlagIsStoredAsInventedOnPricedDaysAndIsNullOnGaps() throws IOException {
        LocalDate today = LocalDate.now(clock);

        for (String slug : DevPriceHistoryTest.seedSlugs()) {
            Map<LocalDate, Boolean> stored = new HashMap<>();
            jdbc.query("""
                    SELECT o.observed_on, o.on_promotion
                    FROM price_observation o
                    JOIN retailer_product rp ON rp.id = o.retailer_product_id
                    JOIN product p ON p.id = rp.product_id
                    WHERE p.slug = ?""", (RowCallbackHandler) row -> stored.put(
                    row.getObject("observed_on", LocalDate.class),
                    row.getObject("on_promotion", Boolean.class)), slug);

            for (DevPrice day : DevPriceHistory.of(slug, today)) {
                assertThat(stored).containsKey(day.date());
                assertThat(stored.get(day.date())).as("%s %s", slug, day.date())
                        .isEqualTo(day.price() == null ? null : day.onPromotion());
            }
        }
    }

    @Test
    void aRowClaimingAReductionDateIsAlsoFlaggedAsReduced() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation WHERE price_reduced_since IS NOT NULL",
                Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation "
                + "WHERE price_reduced_since IS NOT NULL AND price_reduced IS NOT TRUE", Integer.class)).isZero();
    }

    @Test
    void theSameDateGivesTheSamePricesWhateverTheTimeOfDay() {
        LocalDate today = LocalDate.now(clock);

        seedAt(today.atTime(5, 0));
        List<Map<String, Object>> early = prices();
        seedAt(today.atTime(22, 0));

        assertThat(prices()).isNotEmpty().isEqualTo(early);
    }

    @Test
    void aStartRemovesPricesItDidNotInvent() {
        int invented = count("price_observation");
        UUID listing = jdbc.queryForObject("SELECT id FROM retailer_product LIMIT 1", UUID.class);
        UUID strayOutlet = jdbc.queryForObject("INSERT INTO outlet (retailer_id, external_code, name) "
                + "SELECT id, 'qa-stray', 'Stray' FROM retailer WHERE code = 'spar' RETURNING id", UUID.class);
        try {
            jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, "
                    + "status, price) VALUES (?, ?, ?, now(), 'OK', 9.99)", listing, strayOutlet,
                    LocalDate.now(clock).minusDays(200));
            jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, "
                    + "status, price) VALUES (?, ?, ?, now(), 'OK', 9.99)", listing, strayOutlet,
                    LocalDate.now(clock));

            seeder.run(null);

            assertThat(count("price_observation")).isEqualTo(invented);
            assertThat(count("ingestion_run")).isOne();
        } finally {
            jdbc.update("DELETE FROM price_observation WHERE outlet_id = ?", strayOutlet);
            jdbc.update("DELETE FROM outlet WHERE id = ?", strayOutlet);
        }
    }

    /** Without the extra run in {@code seedForToday}: the start itself has to load the products, then their history. */
    @Test
    void theFirstStartOnAnEmptyDatabaseFillsIt() throws IOException {
        int invented = count("price_observation");
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");

        startDevApp(DevDatabase.NAME).close();

        assertThat(count("product")).isEqualTo(DevPriceHistoryTest.seedSlugs().size());
        assertThat(count("price_observation")).isEqualTo(invented);
    }

    @Test
    void startingAgainstADatabaseWithANearlyRightNameStopsTheAppAndLeavesItsPricesAlone() {
        jdbc.execute("CREATE DATABASE pricer_dev_backup");
        JdbcTemplate other = jdbcFor("pricer_dev_backup");
        Flyway.configure().dataSource(other.getDataSource()).load().migrate();
        insertOwnPrice(other);
        List<Map<String, Object>> prices = other.queryForList("SELECT * FROM price_observation");

        assertStartIsRefused("pricer_dev_backup");

        assertThat(prices).hasSize(1);
        assertThat(other.queryForList("SELECT * FROM price_observation")).isEqualTo(prices);
        assertThat(other.queryForObject("SELECT count(*) FROM ingestion_run", Integer.class)).isZero();
    }

    @Test
    void aRefusedStartWritesNothingNotEvenATable() {
        jdbc.execute("CREATE DATABASE old_pricer_dev");

        assertStartIsRefused("old_pricer_dev");

        JdbcTemplate other = jdbcFor("old_pricer_dev");
        assertThat(other.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'"))
                .isEmpty();
    }

    private void assertStartIsRefused(String database) {
        assertThatThrownBy(() -> startDevApp(database).close())
                .hasStackTraceContaining("only runs in 'pricer_dev'");
    }

    private ConfigurableApplicationContext startDevApp(String database) {
        ApplicationContextInitializer<ConfigurableApplicationContext> noTestClasses = app ->
                app.getBeanFactory().registerSingleton("withoutTestClasses", new WithoutTestClasses());
        return new SpringApplicationBuilder(PricerBackendApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("dev")
                .initializers(noTestClasses)
                .run("--spring.datasource.url=" + urlOf(database),
                        "--spring.datasource.username=" + devPostgresContainer.getUsername(),
                        "--spring.datasource.password=" + devPostgresContainer.getPassword());
    }

    private String urlOf(String database) {
        return devPostgresContainer.getJdbcUrl().replace("/" + DevDatabase.NAME, "/" + database);
    }

    private JdbcTemplate jdbcFor(String database) {
        return new JdbcTemplate(new DriverManagerDataSource(urlOf(database), devPostgresContainer.getUsername(),
                devPostgresContainer.getPassword()));
    }

    private static void insertOwnPrice(JdbcTemplate other) {
        UUID retailer = other.queryForObject("INSERT INTO retailer (code, name, website_url) "
                + "VALUES ('qa', 'QA', 'https://example.org') RETURNING id", UUID.class);
        UUID category = other.queryForObject("INSERT INTO category (slug) VALUES ('qa') RETURNING id", UUID.class);
        UUID product = other.queryForObject("INSERT INTO product (slug, name, category_id, unit_type) "
                + "VALUES ('qa', 'QA', ?, 'WEIGHT') RETURNING id", UUID.class, category);
        UUID listing = other.queryForObject("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) "
                + "VALUES (?, ?, '1', 'https://example.org/p') RETURNING id", UUID.class, retailer, product);
        UUID outlet = other.queryForObject("INSERT INTO outlet (retailer_id, external_code, name) "
                + "VALUES (?, 'qa', 'QA') RETURNING id", UUID.class, retailer);
        other.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, "
                + "price) VALUES (?, ?, DATE '2026-12-22', now(), 'OK', 1.39)", listing, outlet);
    }

    private void seedAt(LocalDateTime time) {
        Clock at = Clock.fixed(time.atZone(clock.getZone()).toInstant(), clock.getZone());
        DevHistorySeeder seederAtThatTime = new DevHistorySeeder(jdbc, retailerRepo, ingestionRunRepo, writer, at);
        transactions.executeWithoutResult(status -> seederAtThatTime.run(null));
    }

    private List<Map<String, Object>> prices() {
        return jdbc.queryForList("SELECT retailer_product_id, outlet_id, observed_on, status, price, regular_price, "
                + "on_promotion, price_reduced_since FROM price_observation ORDER BY retailer_product_id, observed_on");
    }

    private static BigDecimal cents(BigDecimal amount) {
        return amount == null ? null : amount.setScale(2);
    }

    private record StoredDay(LocalDate date, String status, BigDecimal price, BigDecimal regularPrice,
                             Boolean onPromotion, LocalDate priceReducedSince) {
    }

    /** A started app scans the whole base package, which in a test run includes the test configurations. */
    private static final class WithoutTestClasses extends TypeExcludeFilter {

        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            return reader.getResource().getURL().getPath().contains("/java/test/");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof WithoutTestClasses;
        }

        @Override
        public int hashCode() {
            return WithoutTestClasses.class.hashCode();
        }
    }

    private Map<String, BadgeResult> badgesBySlug() {
        Map<String, List<PricePoint>> pricePoints = jdbc.query("""
                        SELECT p.slug, o.observed_on, o.price, o.regular_price, o.on_promotion, o.price_reduced_since
                        FROM price_observation o
                        JOIN retailer_product rp ON rp.id = o.retailer_product_id
                        JOIN product p ON p.id = rp.product_id""",
                (row, rowNumber) -> Map.entry(row.getString("slug"), new PricePoint(
                        row.getObject("observed_on", LocalDate.class), row.getBigDecimal("price"),
                        row.getBigDecimal("regular_price"), row.getObject("on_promotion", Boolean.class),
                        row.getObject("price_reduced_since", LocalDate.class))))
                .stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        BadgeThresholds thresholds = new BadgeThresholds(90, 14, new BigDecimal("10"), 3);
        return pricePoints.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                entry -> BadgeEvaluator.evaluate(entry.getValue(), thresholds, clock)));
    }

    private List<Map<String, Object>> history() {
        return jdbc.queryForList("SELECT retailer_product_id, outlet_id, observed_on, fetched_at, status, price, "
                + "regular_price, on_promotion, price_reduced_since FROM price_observation "
                + "ORDER BY retailer_product_id, observed_on");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
