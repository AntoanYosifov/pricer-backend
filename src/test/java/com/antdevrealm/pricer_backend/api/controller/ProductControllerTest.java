package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.Clock;
import java.time.LocalDate;

import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
@Transactional
class ProductControllerTest {

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    Clock clock;

    MockMvc mockMvc;

    @BeforeEach
    void buildMockMvc() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @Test
    void withoutProductsTheAnswerIsAnEmptyArray() throws Exception {
        mockMvc.perform(get("/api/products")).andExpect(status().isOk()).andExpect(content().json("[]", STRICT));
    }

    @Test
    void theAnswerHasTheAgreedShape() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);

        mockMvc.perform(get("/api/products")).andExpect(status().isOk()).andExpect(content().json("""
                [{"slug": "butter", "name": "Butter", "category": "butter", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/butter",
                   "price": 1.60, "observedOn": "%s",
                   "badge": {"type": "LOWEST_SEEN", "usualPrice": 2.00, "percentBelowUsual": 20.0}}]}]"""
                .formatted(today), STRICT));
    }

    @Test
    void theDetailsHaveTheAgreedShape() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);
        jdbc.update("DELETE FROM price_observation WHERE observed_on < ?", today.minusDays(1));
        jdbc.update("UPDATE price_observation SET on_promotion = true WHERE observed_on = ?", today);

        mockMvc.perform(get("/api/products/butter")).andExpect(status().isOk()).andExpect(content().json("""
                {"slug": "butter", "name": "Butter", "category": "butter", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/butter",
                   "price": 1.60, "observedOn": "%s",
                   "badge": {"type": "STILL_LEARNING", "usualPrice": null, "percentBelowUsual": null},
                   "history": [
                     {"observedOn": "%s", "price": 2.00, "onPromotion": null},
                     {"observedOn": "%s", "price": 1.60, "onPromotion": true}]}]}"""
                .formatted(today, today.minusDays(1), today), STRICT));
    }

    @Test
    void anUnknownSlugIsNotFound() throws Exception {
        mockMvc.perform(get("/api/products/butter")).andExpect(status().isNotFound());
    }

    private void insertButter(LocalDate today) {
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('butter') RETURNING id),
                     p AS (INSERT INTO product (slug, name, category_id, unit_type)
                           SELECT 'butter', 'Butter', id, 'WEIGHT' FROM c RETURNING id),
                     r AS (INSERT INTO retailer (code, name, website_url)
                           VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id),
                     o AS (INSERT INTO outlet (retailer_id, external_code, name, is_default)
                           SELECT id, '8999', 'National', true FROM r RETURNING id),
                     l AS (INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                           SELECT r.id, p.id, '1', 'https://example.org/butter' FROM r, p RETURNING id)
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT l.id, o.id, DATE '%s' - daysAgo, now(), 'OK', CASE daysAgo WHEN 0 THEN 1.60 ELSE 2.00 END
                FROM l, o, generate_series(0, 14) AS daysAgo""".formatted(today));
    }
}
