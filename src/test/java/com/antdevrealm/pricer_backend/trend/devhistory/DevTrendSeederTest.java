package com.antdevrealm.pricer_backend.trend.devhistory;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The seeder built by hand with a fixed clock. A rolled-back test database stands in for the dev one. */
@IntegrationTest
@Transactional
class DevTrendSeederTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PriceIndexStore priceIndexStore;

    @BeforeEach
    void insertProducts() {
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('c') RETURNING id)
                INSERT INTO product (slug, name, category_id, unit_type, price_index_code)
                SELECT slug, slug, c.id, 'WEIGHT', code FROM c, (VALUES
                    ('milk', '01141'), ('cheese', '01145'), ('butter', '01152'), ('water', '01250'),
                    ('no-group', NULL)) AS p (slug, code)""");
    }

    private void seedAt(String instant) {
        new DevTrendSeeder(jdbc, priceIndexStore, Clock.fixed(Instant.parse(instant), ZoneId.of("Europe/Vienna")))
                .run(null);
    }

    private List<String> trend() {
        return jdbc.queryForList("""
                SELECT g.code || ' ' || i.month || ' ' || i.index_value
                FROM price_index_group g JOIN price_index i ON i.price_index_group_id = g.id
                ORDER BY g.code, i.month""", String.class);
    }

    private String newestMonth() {
        return jdbc.queryForObject("SELECT to_char(max(month), 'YYYY-MM') FROM price_index", String.class);
    }

    @Test
    void theTrendEndsTheMonthBeforeTheClocksMonthAlsoInJanuary() {
        seedAt("2027-01-15T06:00:00Z");

        assertThat(newestMonth()).isEqualTo("2026-12");
    }

    @Test
    void anotherStartOnTheSameDayGivesTheSameTrend() {
        seedAt("2026-12-15T06:00:00Z");
        List<String> first = trend();

        seedAt("2026-12-15T18:00:00Z");

        assertThat(first).isNotEmpty();
        assertThat(trend()).isEqualTo(first);
    }

    @Test
    void aStartInALaterMonthReplacesTheTrend() {
        seedAt("2026-12-15T06:00:00Z");
        int values = trend().size();

        seedAt("2027-03-15T06:00:00Z");

        assertThat(newestMonth()).isEqualTo("2027-02");
        assertThat(trend()).hasSize(values);
    }

    /** Editing the seed file can leave fewer food groups than before. The next dev start must still work. */
    @Test
    void aStartStillWorksAfterProductsMovedToFewerFoodGroups() {
        seedAt("2026-12-15T06:00:00Z");
        int values = trend().size();
        jdbc.update("UPDATE product SET price_index_code = '01141' WHERE price_index_code IS NOT NULL");

        seedAt("2026-12-16T06:00:00Z");

        assertThat(trend()).hasSizeLessThan(values);
    }
}
