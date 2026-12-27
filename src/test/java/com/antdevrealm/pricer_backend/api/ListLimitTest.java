package com.antdevrealm.pricer_backend.api;

import com.antdevrealm.pricer_backend.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Finds every list endpoint by itself, so a new one is covered without a new test. */
@IntegrationTest
@Transactional
class ListLimitTest {

    private static final int LIMIT = 100;

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping handlerMapping;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void noAnswerHoldsMoreThanOneHundredEntries() throws Exception {
        // One more category, product, store and listing than an answer may hold.
        jdbc.update("""
                WITH n AS (SELECT generate_series(1, ?) AS number),
                     c AS (INSERT INTO category (slug) SELECT 'c-' || number FROM n RETURNING id, slug),
                     p AS (INSERT INTO product (slug, name, category_id, unit_type)
                           SELECT replace(slug, 'c', 'p'), slug, id, 'WEIGHT' FROM c RETURNING id, name),
                     r AS (INSERT INTO retailer (code, name, website_url)
                           SELECT 'c-' || number, 'R', 'https://example.org' FROM n RETURNING id, code)
                INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                SELECT r.id, p.id, '1', 'https://example.org' FROM r JOIN p ON p.name = r.code""", LIMIT + 1);
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();

        List<String> paths = listPaths();
        assertThat(paths).contains("/api/products");
        for (String path : paths) {
            String answer = mockMvc.perform(get(path)).andReturn().getResponse().getContentAsString();
            assertThat(longestListIn(JsonMapper.builder().build().readTree(answer)))
                    .as("GET %s returns a list without a limit, so it grows with the database. Fix: return one page, "
                            + "as GET /api/products does, and let the query read only that page", path)
                    .isLessThanOrEqualTo(LIMIT);
        }
    }

    /** A path with a variable asks for one thing, not for a list. */
    private List<String> listPaths() {
        return handlerMapping.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getPackageName().startsWith("com.antdevrealm"))
                .filter(entry -> entry.getKey().getMethodsCondition().isEmpty()
                        || entry.getKey().getMethodsCondition().getMethods().contains(RequestMethod.GET))
                .flatMap(entry -> entry.getKey().getPatternValues().stream())
                .filter(path -> !path.contains("{"))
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
