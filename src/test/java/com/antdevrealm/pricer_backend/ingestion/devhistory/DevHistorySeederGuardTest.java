package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** The shared test database has another name, so here it stands in for the real one. */
@IntegrationTest
@Transactional
class DevHistorySeederGuardTest {

    @Autowired
    ApplicationContext context;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RetailerRepository retailerRepo;
    @Autowired
    IngestionRunRepository ingestionRunRepo;
    @Autowired
    PriceObservationWriter writer;
    @Autowired
    Clock clock;

    @Test
    void withoutTheDevProfileThereIsNoSeeder() {
        assertThat(context.getBeansOfType(DevHistorySeeder.class)).isEmpty();
    }

    @Test
    void refusesADatabaseWithAnotherNameAndLeavesItsRowsUntouched() {
        insertOnePrice();
        List<Map<String, Object>> prices = jdbc.queryForList("SELECT * FROM price_observation");
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT * FROM ingestion_run");
        DevHistorySeeder seeder = new DevHistorySeeder(jdbc, retailerRepo, ingestionRunRepo, writer, clock);

        assertThatThrownBy(() -> seeder.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only runs in 'pricer_dev'");

        assertThat(prices).hasSize(1);
        assertThat(jdbc.queryForList("SELECT * FROM price_observation")).isEqualTo(prices);
        assertThat(jdbc.queryForList("SELECT * FROM ingestion_run")).isEqualTo(runs);
    }

    // ---- adversarial additions (qa-tester, issue #50) ----

    @Test
    void onlyTheDevProfileCreatesTheSeeder() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(RetailerRepository.class, () -> mock(RetailerRepository.class))
                .withBean(IngestionRunRepository.class, () -> mock(IngestionRunRepository.class))
                .withBean(PriceObservationWriter.class, () -> mock(PriceObservationWriter.class))
                .withBean(Clock.class, () -> clock)
                .withUserConfiguration(DevHistorySeeder.class);

        runner.withPropertyValues("spring.profiles.active=dev")
                .run(app -> assertThat(app).hasSingleBean(DevHistorySeeder.class));
        runner.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(DevHistorySeeder.class));
        runner.withPropertyValues("spring.profiles.active=prod")
                .run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(DevHistorySeeder.class));
    }

    private void insertOnePrice() {
        UUID retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        UUID category = id("INSERT INTO category (slug) VALUES ('butter') RETURNING id");
        UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('butter', 'Butter', ?, 'WEIGHT') RETURNING id", category);
        UUID listing = id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, '1', 'https://example.org/p') RETURNING id", retailer, product);
        UUID outlet = id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, '8999', 'National', true) RETURNING id", retailer);
        UUID run = id("INSERT INTO ingestion_run (retailer_id, kind, status, started_at) VALUES (?, 'PRICE', 'RUNNING', now()) RETURNING id", retailer);
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, ingestion_run_id, status, price) "
                + "VALUES (?, ?, DATE '2026-12-22', now(), ?, 'OK', 1.39)", listing, outlet, run);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }
}
