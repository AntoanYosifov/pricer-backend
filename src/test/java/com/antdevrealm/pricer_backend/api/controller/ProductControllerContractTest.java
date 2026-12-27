package com.antdevrealm.pricer_backend.api.controller;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.antdevrealm.pricer_backend.IntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Written from the acceptance criteria of issues #53 and #56. Extends ProductControllerTest, does not repeat it. */
@IntegrationTest
@Transactional
class ProductControllerContractTest {

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    EntityManagerFactory entityManagerFactory;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    Clock clock;

    MockMvc mockMvc;
    LocalDate today;
    UUID category;
    UUID spar;
    UUID sparOutlet;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        today = LocalDate.now(clock);
        category = id("INSERT INTO category (slug) VALUES ('dairy') RETURNING id");
        spar = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') "
                + "RETURNING id");
        sparOutlet = id("INSERT INTO outlet (retailer_id, external_code, name, is_default) "
                + "VALUES (?, '8999', 'National', true) RETURNING id", spar);
    }

    @Test
    void absentValuesAreWrittenAsNullAndAProductWithoutAStoreHasAnEmptyList() throws Exception {
        listing("a-never", 0);
        UUID stale = listing("b-stale", 1);
        observe(stale, 4, "1.50");
        UUID gone = listing("c-gone", 2);
        observe(gone, 1, "1.50");
        observe(gone, 0, null);
        UUID fresh = listing("d-new", 3);
        observe(fresh, 0, "1.50");
        product("e-unsold");

        mockMvc.perform(get("/api/products"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"page\": 0, \"size\": 20, \"totalProducts\": 5, \"totalPages\": 1, "
                        + "\"products\": [" + String.join(",",
                        json("a-never", "null", "null", "NO_CURRENT_PRICE"),
                        json("b-stale", "1.50", quoted(today.minusDays(4)), "NO_CURRENT_PRICE"),
                        json("c-gone", "null", quoted(today), "NO_CURRENT_PRICE"),
                        json("d-new", "1.50", quoted(today), "STILL_LEARNING"),
                        """
                        {"slug": "e-unsold", "name": "e-unsold", "category": "dairy", "unitType": "WEIGHT",
                         "stores": []}""") + "]}", STRICT));
    }

    @Test
    void theEndpointRunsAsManyStatementsForFiftyProductsAsForOne() throws Exception {
        UUID billa = id("INSERT INTO retailer (code, name, website_url) VALUES ('billa', 'BILLA', "
                + "'https://example.org') RETURNING id");
        UUID billaOutlet = id("INSERT INTO outlet (retailer_id, external_code, name, is_default) "
                + "VALUES (?, 'online', 'Online', true) RETURNING id", billa);
        addProductWithTwoStores(0, billa, billaOutlet);
        long forOne = statementsOfOneRequest();

        for (int number = 1; number < 50; number++) {
            addProductWithTwoStores(number, billa, billaOutlet);
        }

        assertThat(forOne).isBetween(1L, 4L);
        assertThat(statementsOfOneRequest()).isEqualTo(forOne);
    }

    @Test
    void theQueriesSelectOnlyColumnsTheAnswerNeeds() throws Exception {
        observe(listing("butter", 0), 0, "1.50");
        Logger sqlLogger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
        Level before = sqlLogger.getLevel();
        ListAppender<ILoggingEvent> statements = new ListAppender<>();
        statements.start();
        sqlLogger.setLevel(Level.DEBUG);
        sqlLogger.addAppender(statements);
        try {
            mockMvc.perform(get("/api/products")).andExpect(status().isOk());
        } finally {
            sqlLogger.detachAppender(statements);
            sqlLogger.setLevel(before);
        }

        List<String> selects = statements.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(selects).hasSizeBetween(1, 4).allSatisfy(sql -> assertThat(sql)
                .contains("select")
                .doesNotContain("created_at", "website_url", ".ean", "brand", "pack_size", "pack_unit",
                        "base_factor", "catalog_refreshed_at", "fetched_at", "ingestion_run_id",
                        "source_price_date", "regular_price", "price_reduced_since", "omnibus_price", "unit_price", "source_unit", "everyday_low_price",
                        "multibuy_discount", "percentage_discount", "app_voucher", "price_reduction_reason"));
    }

    private void addProductWithTwoStores(int number, UUID billa, UUID billaOutlet) {
        String slug = "p-" + number;
        UUID productId = product(slug);
        UUID atSpar = listing(productId, spar, slug);
        for (int daysAgo = 0; daysAgo < 15; daysAgo++) {
            observe(atSpar, daysAgo, "1.00");
        }
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, "
                + "price) VALUES (?, ?, ?, now(), 'OK', 1.10)", listing(productId, billa, slug), billaOutlet, today);
    }

    private long statementsOfOneRequest() throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            mockMvc.perform(get("/api/products?size=100")).andExpect(status().isOk());
            assertThat(statistics.getEntityLoadCount()).isZero();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private static String json(String slug, String price, String observedOn, String badgeType) {
        return """
                {"slug": "%1$s", "name": "%1$s", "category": "dairy", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/p",
                   "price": %2$s, "observedOn": %3$s,
                   "badge": {"type": "%4$s", "usualPrice": null, "percentBelowUsual": null}}]}"""
                .formatted(slug, price, observedOn, badgeType);
    }

    private static String quoted(LocalDate date) {
        return "\"" + date + "\"";
    }

    private UUID listing(String slug, int number) {
        return listing(product(slug), spar, String.valueOf(number));
    }

    private UUID listing(UUID productId, UUID retailer, String externalId) {
        return id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) "
                + "VALUES (?, ?, ?, 'https://example.org/p') RETURNING id", retailer, productId, externalId);
    }

    private UUID product(String slug) {
        return id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, ?, ?, 'WEIGHT') RETURNING id",
                slug, slug, category);
    }

    private void observe(UUID listing, int daysAgo, String price) {
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, "
                        + "price) VALUES (?, ?, ?, now(), ?, ?)", listing, sparOutlet, today.minusDays(daysAgo),
                price == null ? "UNAVAILABLE" : "OK", price == null ? null : new BigDecimal(price));
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }
}
