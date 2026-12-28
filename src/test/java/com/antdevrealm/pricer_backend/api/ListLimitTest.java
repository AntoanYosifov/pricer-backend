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
    private static final Map<String, String> EXAMPLES = Map.of("/api/products/{slug}", "/api/products/p-1");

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
                           SELECT replace(slug, 'c', 'p'), slug, (SELECT id FROM c WHERE slug = 'c-1'), 'WEIGHT'
                           FROM c RETURNING id, name),
                     r AS (INSERT INTO retailer (code, name, website_url)
                           SELECT 'c-' || number, 'R', 'https://example.org' FROM n RETURNING id, code)
                INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                SELECT r.id, p.id, '1', 'https://example.org' FROM r JOIN p ON p.name = r.code""", LIMIT + 1);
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
