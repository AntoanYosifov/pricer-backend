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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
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
    void withoutProductsThePageIsEmpty() throws Exception {
        mockMvc.perform(get("/api/products")).andExpect(status().isOk()).andExpect(content().json("""
                {"products": [], "page": 0, "size": 20, "totalProducts": 0, "totalPages": 0}""", STRICT));
    }

    @Test
    void theAnswerHasTheAgreedShape() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);

        mockMvc.perform(get("/api/products")).andExpect(status().isOk()).andExpect(content().json("""
                {"page": 0, "size": 20, "totalProducts": 1, "totalPages": 1, "products": [
                 {"slug": "butter", "name": "Butter", "category": "butter", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/butter",
                   "price": 1.60, "unitPrice": null, "observedOn": "%s",
                   "badge": {"type": "LOWEST_SEEN", "usualPrice": 2.00, "percentBelowUsual": 20.0}}]}]}"""
                .formatted(today), STRICT));
    }

    @Test
    void thePageParametersReachTheAnswer() throws Exception {
        insertButter(LocalDate.now(clock));
        jdbc.update("INSERT INTO product (slug, name, category_id, unit_type) "
                + "SELECT 'buttermilch', 'Buttermilch', id, 'VOLUME' FROM category");

        mockMvc.perform(get("/api/products?search=MILCH&category=butter&page=1&size=1")).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"products": [], "page": 1, "size": 1, "totalProducts": 1, "totalPages": 1}""", STRICT));
    }

    @Test
    void anEmptyParameterMeansItsDefault() throws Exception {
        mockMvc.perform(get("/api/products?search=&category=&page=&size=")).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"products": [], "page": 0, "size": 20, "totalProducts": 0, "totalPages": 0}""", STRICT));
    }

    @Test
    void aPageThatCannotExistIsRefusedWithTheReason() throws Exception {
        for (String query : List.of("page=-1", "size=0", "size=-1", "size=101", "page=x", "size=1.5",
                "page=2147483648", "search=a%00", "category=%00")) {
            assertThat(mockMvc.perform(get(URI.create("/api/products?" + query))).andReturn().getResponse().getStatus())
                    .as(query).isEqualTo(400);
        }
        mockMvc.perform(get("/api/products?size=100")).andExpect(status().isOk());
        mockMvc.perform(get("/api/products?size=101")).andExpect(content().json("""
                {"status": 400, "detail": "size must be between 1 and 100"}"""));
    }

    @Test
    void theDetailsHaveTheAgreedShape() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);
        jdbc.update("DELETE FROM price_observation WHERE observed_on < ?", today.minusDays(1));
        jdbc.update("UPDATE price_observation SET on_promotion = true, source_unit_price = 6.4, "
                + "source_unit_quantity = 1, source_unit = 'kg' WHERE observed_on = ?", today);

        mockMvc.perform(get("/api/products/butter")).andExpect(status().isOk()).andExpect(content().json("""
                {"slug": "butter", "name": "Butter", "category": "butter", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/butter",
                   "price": 1.60, "unitPrice": 6.40, "observedOn": "%s",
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

    @Test
    void aSlugThatOnlyResemblesAKnownOneIsNotFound() throws Exception {
        insertButter(LocalDate.now(clock));
        mockMvc.perform(get("/api/products/{slug}", "butter")).andExpect(status().isOk());

        for (String slug : List.of("Butter", "butte", "butterx", "butte_", "%", "butte%", "butter ", " butter",
                "butter.json")) {
            assertThat(mockMvc.perform(get("/api/products/{slug}", slug)).andReturn().getResponse().getStatus())
                    .as("slug '%s'", slug).isEqualTo(404);
        }
    }

    @Test
    void aSlugWithAHyphenAndADotIsFoundWhole() throws Exception {
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('milch') RETURNING id)
                INSERT INTO product (slug, name, category_id, unit_type)
                SELECT 'h-milch-3.5', 'H-Milch', id, 'VOLUME' FROM c""");

        mockMvc.perform(get("/api/products/{slug}", "h-milch-3.5")).andExpect(status().isOk()).andExpect(content().json("""
                {"slug": "h-milch-3.5", "name": "H-Milch", "category": "milch", "unitType": "VOLUME", "stores": []}""",
                STRICT));
    }

    @Test
    void gapsAreSpelledOutAsNullsAndAStoreWithoutObservationsHasAnEmptyHistory() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);
        jdbc.update("DELETE FROM price_observation");
        addStore("billa", "BILLA");
        observe("spar", today, 2, "2.00");
        observe("spar", today, 0, null);

        mockMvc.perform(get("/api/products/butter")).andExpect(status().isOk()).andExpect(content().json("""
                {"slug": "butter", "name": "Butter", "category": "butter", "unitType": "WEIGHT", "stores": [
                  {"retailerCode": "billa", "retailerName": "BILLA", "url": "https://example.org/billa",
                   "price": null, "unitPrice": null, "observedOn": null,
                   "badge": {"type": "NO_CURRENT_PRICE", "usualPrice": null, "percentBelowUsual": null},
                   "history": []},
                  {"retailerCode": "spar", "retailerName": "SPAR", "url": "https://example.org/butter",
                   "price": null, "unitPrice": null, "observedOn": "%s",
                   "badge": {"type": "NO_CURRENT_PRICE", "usualPrice": null, "percentBelowUsual": null},
                   "history": [
                     {"observedOn": "%s", "price": 2.00, "onPromotion": null},
                     {"observedOn": "%s", "price": null, "onPromotion": null}]}]}"""
                .formatted(today, today.minusDays(2), today), STRICT));
    }

    @Test
    void theDetailsWithoutHistoryAreTheListEntryInEveryBadgeState() throws Exception {
        LocalDate today = LocalDate.now(clock);
        insertButter(today);
        for (String code : List.of("never", "gone", "stale", "learning", "higher", "normal", "future", "good")) {
            addStore(code, code);
        }
        observe("good", today, 0, "1.50");
        observe("good", today, 1, "1.00");
        for (int daysAgo = 2; daysAgo <= 15; daysAgo++) {
            observe("good", today, daysAgo, "2.00");
        }
        for (int daysAgo = 1; daysAgo <= 15; daysAgo++) {
            observe("gone", today, daysAgo, "1.00");
            observe("stale", today, daysAgo + 3, "1.00");
            observe("higher", today, daysAgo, "2.00");
            observe("normal", today, daysAgo, "1.19");
        }
        observe("gone", today, 0, null);
        observe("learning", today, 0, "1.00");
        observe("higher", today, 0, "2.50");
        observe("normal", today, 0, "1.19");
        observe("future", today, -1, "9.99");

        JsonNode list = json("/api/products").get("products");
        JsonNode details = json("/api/products/butter");
        for (JsonNode store : details.get("stores")) {
            assertThat(store.has("history")).isTrue();
            ((ObjectNode) store).remove("history");
        }

        assertThat(list.size()).isEqualTo(1);
        assertThat((Object) details).isEqualTo(list.get(0));
        JsonNode stores = list.get(0).get("stores");
        assertThat(stores.size()).isEqualTo(9);
        assertThat(badgeType(stores, "good")).isEqualTo("GOOD_PRICE");
        assertThat(badgeType(stores, "spar")).isEqualTo("LOWEST_SEEN");
        assertThat(badgeType(stores, "never")).isEqualTo("NO_CURRENT_PRICE");
        assertThat(badgeType(stores, "gone")).isEqualTo("NO_CURRENT_PRICE");
        assertThat(badgeType(stores, "stale")).isEqualTo("NO_CURRENT_PRICE");
        assertThat(badgeType(stores, "future")).isEqualTo("NO_CURRENT_PRICE");
        assertThat(badgeType(stores, "learning")).isEqualTo("STILL_LEARNING");
        assertThat(badgeType(stores, "higher")).isEqualTo("HIGHER_THAN_USUAL");
        assertThat(badgeType(stores, "normal")).isEqualTo("NORMAL");
    }

    private static String badgeType(JsonNode stores, String retailerCode) {
        for (JsonNode store : stores) {
            if (store.get("retailerCode").asString().equals(retailerCode)) {
                return store.get("badge").get("type").asString();
            }
        }
        throw new AssertionError("no store " + retailerCode);
    }

    private JsonNode json(String path) throws Exception {
        return JsonMapper.builder().build().readTree(mockMvc.perform(get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void addStore(String code, String name) {
        jdbc.update("""
                WITH r AS (INSERT INTO retailer (code, name, website_url)
                           VALUES (?, ?, 'https://example.org') RETURNING id),
                     o AS (INSERT INTO outlet (retailer_id, external_code, name, is_default)
                           SELECT id, 'online', 'Online', true FROM r)
                INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                SELECT r.id, p.id, '1', ? FROM r, product p WHERE p.slug = 'butter'""",
                code, name, "https://example.org/" + code);
    }

    private void observe(String retailerCode, LocalDate today, int daysAgo, String price) {
        jdbc.update("""
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT l.id, o.id, ?, now(), ?, ?
                FROM retailer r
                JOIN retailer_product l ON l.retailer_id = r.id
                JOIN outlet o ON o.retailer_id = r.id AND o.is_default
                WHERE r.code = ?""",
                today.minusDays(daysAgo), price == null ? "UNAVAILABLE" : "OK",
                price == null ? null : new BigDecimal(price), retailerCode);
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
