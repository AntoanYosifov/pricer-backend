package com.antdevrealm.pricer_backend.ingestion.devhistory;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the app as a developer does, with the real seed file and the switches of a live setup turned on. It has its
 * own container because the seeder only accepts a database with the dev name.
 */
@SpringBootTest(properties = {
        "PRICER_SPAR_INGESTION_ENABLED=true",
        "SPAR_PRICE_URL=http://localhost:1/price",
        "PRICER_HEARTBEAT_URL=http://localhost:1/ping"})
@ActiveProfiles("dev")
class DevHistorySeederTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class DevDatabase {

        @Bean
        @ServiceConnection
        PostgreSQLContainer devPostgresContainer() {
            return new PostgreSQLContainer("postgres:17-alpine").withDatabaseName(DevHistorySeeder.DEV_DATABASE);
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

    @BeforeEach
    void seedForToday() {
        seeder.run(null);
    }

    @Test
    void theDevProfileUsesItsOwnDatabaseAndMakesNoLiveCalls() {
        assertThat(environment.getProperty("spring.datasource.url")).endsWith("/pricer_dev");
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

    @Test
    void someOrdinaryProductsHavePastPromotionsAndSomeHaveUnavailableDays() {
        LocalDate weekAgo = LocalDate.now(clock).minusDays(7);

        assertThat(jdbc.queryForObject("SELECT count(DISTINCT retailer_product_id) FROM price_observation "
                + "WHERE on_promotion AND observed_on < ?", Integer.class, weekAgo)).isGreaterThan(1);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT retailer_product_id) FROM price_observation "
                + "WHERE status = 'UNAVAILABLE' AND observed_on < ?", Integer.class, weekAgo)).isGreaterThan(1);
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
        BadgeThresholds thresholds = new BadgeThresholds(90, 14, new BigDecimal("10"));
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
