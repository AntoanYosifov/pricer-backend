package com.antdevrealm.pricer_backend.api;

import com.antdevrealm.pricer_backend.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Finds every GET endpoint by itself, so a new one is covered without a new test. */
@IntegrationTest
@Transactional
class ListLimitTest {

    private static final int LIMIT = 100;

    /** For a path with a variable, a value that exists. All products are in category c-1. */
    private static final Map<String, String> EXAMPLES = Map.of("/api/products/{slug}", "/api/products/p-1",
            "/api/products/{slug}/national-trend", "/api/products/p-1/national-trend");

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping handlerMapping;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void noAnswerHoldsMoreThanOneHundredEntries() throws Exception {
        fillEveryTable();
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();

        List<String> paths = getPaths();
        assertThat(paths).contains("/api/products", "/api/products/{slug}");
        for (String path : paths) {
            String url = EXAMPLES.getOrDefault(path, path);
            assertThat(url).as("GET %s can't be called without a value. Fix: add an example to EXAMPLES", path)
                    .doesNotContain("{");

            MockHttpServletResponse answer = mockMvc.perform(get(url)).andReturn().getResponse();
            assertThat(answer.getStatus())
                    .as("GET %s must answer 200, or its lists are never checked. Fix: add an example to EXAMPLES", url)
                    .isEqualTo(200);
            assertHoldsNoLongList(url, answer);

            MockHttpServletResponse tooLarge = mockMvc.perform(get(url).param("size", String.valueOf(LIMIT + 1)))
                    .andReturn().getResponse();
            if (tooLarge.getStatus() != 400) {
                assertHoldsNoLongList(url + "?size=" + (LIMIT + 1), tooLarge);
            }
        }
    }

    /** Puts more rows into every table than an answer may hold, so a list of any of them would show. */
    private void fillEveryTable() {
        int rows = LIMIT + 1;
        jdbc.update("""
                WITH n AS (SELECT generate_series(1, ?) AS number),
                     c AS (INSERT INTO category (slug) SELECT 'c-' || number FROM n RETURNING id, slug),
                     p AS (INSERT INTO product (slug, name, category_id, unit_type)
                           SELECT replace(slug, 'c', 'p'), slug, (SELECT id FROM c WHERE slug = 'c-1'), 'WEIGHT'
                           FROM c RETURNING id, name),
                     r AS (INSERT INTO retailer (code, name, website_url)
                           SELECT 'c-' || number, 'R', 'https://example.org' FROM n RETURNING id, code)
                INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                SELECT r.id, p.id, '1', 'https://example.org' FROM r JOIN p ON p.name = r.code""", rows);
        jdbc.update("""
                INSERT INTO outlet (retailer_id, external_code, name, is_default)
                SELECT id, '1', 'Outlet', true FROM retailer""");
        jdbc.update("""
                INSERT INTO ingestion_run (retailer_id, kind, status, started_at)
                SELECT id, 'PRICE', 'SUCCESS', now() FROM retailer""");
        jdbc.update("""
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT rp.id, o.id, CURRENT_DATE - day, now(), 'OK', 1
                FROM retailer_product rp
                JOIN product p ON p.id = rp.product_id AND p.slug = 'p-1'
                JOIN outlet o ON o.retailer_id = rp.retailer_id
                CROSS JOIN generate_series(0, ?) AS day""", LIMIT);
        jdbc.update("INSERT INTO price_index_group (code, name) SELECT 'g-' || number, 'G' FROM generate_series(1, ?) AS number", rows);
        jdbc.update("""
                INSERT INTO price_index (price_index_group_id, month, index_value)
                SELECT id, date_trunc('month', CURRENT_DATE) - number * INTERVAL '1 month', 100
                FROM price_index_group CROSS JOIN generate_series(1, ?) AS number
                WHERE code = 'g-1'""", rows);
        jdbc.update("UPDATE product SET price_index_code = 'g-1'");

        List<String> tables = jdbc.queryForList("SELECT tablename FROM pg_tables "
                + "WHERE schemaname = current_schema() AND tablename <> 'flyway_schema_history'", String.class);
        assertThat(tables).contains("price_observation").allSatisfy(table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class))
                        .as("table %s has too few rows to show a missing limit. Fix: fill it in fillEveryTable", table)
                        .isGreaterThan(LIMIT));
    }

    private static void assertHoldsNoLongList(String url, MockHttpServletResponse answer) throws Exception {
        assertThat(longestListIn(JsonMapper.builder().build().readTree(answer.getContentAsString())))
                .as("GET %s returns a list without a limit, so it grows with the database. Fix: return one page "
                        + "with a maximum size, as GET /api/products does, and let the query read only that page", url)
                .isLessThanOrEqualTo(LIMIT);
    }

    private List<String> getPaths() {
        return handlerMapping.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getPackageName().startsWith("com.antdevrealm"))
                .filter(entry -> entry.getKey().getMethodsCondition().isEmpty()
                        || entry.getKey().getMethodsCondition().getMethods().contains(RequestMethod.GET))
                .flatMap(entry -> entry.getKey().getPatternValues().stream())
                .toList();
    }

    private static int longestListIn(JsonNode node) {
        int longest = node.isArray() ? node.size() : 0;
        for (JsonNode child : node) {
            longest = Math.max(longest, longestListIn(child));
        }
        return longest;
    }
}
