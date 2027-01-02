package com.antdevrealm.pricer_backend.api.controller;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.antdevrealm.pricer_backend.IntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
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
                        "source_price_date", "regular_price", "price_reduced_since", "omnibus_price", ".unit_price", "everyday_low_price",
                        "multibuy_discount", "percentage_discount", "app_voucher", "price_reduction_reason"));
    }

    @Test
    void pagesReadOneByOneGiveExactlyTheEntriesOfTheWholeList() throws Exception {
        UUID billa = id("INSERT INTO retailer (code, name, website_url) VALUES ('billa', 'BILLA', "
                + "'https://example.org') RETURNING id");
        // Zero, one or two stores per product, each with its own price, inserted against the slug order.
        for (int number = 22; number >= 0; number--) {
            String slug = "p-%02d".formatted(number);
            UUID productId = product(slug);
            if (number % 3 >= 1) {
                observe(listing(productId, spar, slug), 0, number + ".01");
            }
            if (number % 3 == 2) {
                listing(productId, billa, slug);
            }
        }
        JsonNode whole = answer("size=100").get("products");
        assertThat(whole.size()).isEqualTo(23);

        for (int size : new int[]{1, 2, 7, 20, 22, 23, 24}) {
            int totalPages = (23 + size - 1) / size;
            List<JsonNode> read = new ArrayList<>();
            for (int page = 0; page < totalPages; page++) {
                JsonNode answer = answer("page=" + page + "&size=" + size);
                assertThat(answer.get("totalProducts").asLong()).as("size %s page %s", size, page).isEqualTo(23);
                assertThat(answer.get("totalPages").asInt()).as("size %s page %s", size, page).isEqualTo(totalPages);
                answer.get("products").forEach(read::add);
            }
            List<JsonNode> expected = new ArrayList<>();
            whole.forEach(expected::add);
            assertThat(read).as("size %s", size).containsExactlyElementsOf(expected);
            JsonNode pastTheEnd = answer("page=" + totalPages + "&size=" + size);
            assertThat(pastTheEnd.get("products").size()).isZero();
            assertThat(pastTheEnd.get("totalProducts").asLong()).isEqualTo(23);
            assertThat(pastTheEnd.get("totalPages").asInt()).isEqualTo(totalPages);
        }
    }

    @Test
    void theDefaultPageHoldsTwentyAndTheLargestOneHundred() throws Exception {
        products(101);

        JsonNode defaults = answer("");
        assertThat(defaults.get("products").size()).isEqualTo(20);
        assertThat(defaults.get("page").asInt()).isZero();
        assertThat(defaults.get("size").asInt()).isEqualTo(20);
        assertThat(defaults.get("totalPages").asInt()).isEqualTo(6);
        assertThat(answer("size=100").get("products").size()).isEqualTo(100);
        assertThat(answer("size=100").get("totalPages").asInt()).isEqualTo(2);
        assertThat(answer("size=100&page=1").get("products").size()).isEqualTo(1);
    }

    @Test
    void aTotalThatFillsThePagesExactlyHasNoExtraPage() throws Exception {
        products(40);

        for (int page = 0; page <= 2; page++) {
            JsonNode answer = answer("page=" + page);
            assertThat(answer.get("products").size()).as("page %s", page).isEqualTo(page < 2 ? 20 : 0);
            assertThat(answer.get("totalProducts").asLong()).as("page %s", page).isEqualTo(40);
            assertThat(answer.get("totalPages").asInt()).as("page %s", page).isEqualTo(2);
        }
    }

    @Test
    void aHugePageNumberIsAnEmptyPageWhoseTotalsStillObeyTheFilters() throws Exception {
        products(5);
        UUID other = id("INSERT INTO category (slug) VALUES ('bread') RETURNING id");
        jdbc.update("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('p-bread', 'p-bread', ?, "
                + "'WEIGHT')", other);

        // 21474836 * 100 still fits an int offset, 21474837 * 100 no longer does.
        for (String page : List.of("21474836", "21474837", "2147483647")) {
            JsonNode answer = answer("size=100&category=dairy&search=p-&page=" + page);
            assertThat(answer.get("products").size()).as("page %s", page).isZero();
            assertThat(answer.get("totalProducts").asLong()).as("page %s", page).isEqualTo(5);
            assertThat(answer.get("totalPages").asInt()).as("page %s", page).isEqualTo(1);
            assertThat(answer("size=100&search=nothing&page=" + page).get("totalProducts").asLong()).isZero();
        }
    }

    @Test
    void everyRefusedPageOrSizeNamesTheParameterInDetail() throws Exception {
        SoftAssertions softly = new SoftAssertions();
        for (String query : List.of("page=-1", "page=-2147483648", "page=x", "page=1.5", "page=2147483648",
                "page=-2147483649", "size=0", "size=-1", "size=101", "size=2147483647", "size=2147483648", "size=x",
                "size=1e2", "category=nope&size=101", "search=nothing&page=-1")) {
            String parameter = query.contains("page=") ? "page" : "size";
            MockHttpServletResponse response = mockMvc.perform(get(URI.create("/api/products?" + query)))
                    .andReturn().getResponse();
            softly.assertThat(response.getStatus()).as(query).isEqualTo(400);
            softly.assertThat(response.getContentType()).as(query).isEqualTo("application/problem+json");
            softly.assertThat(detailOf(response)).as(query).containsIgnoringCase(parameter);
        }
        softly.assertAll();
    }

    @Test
    void aNullCharacterAnywhereInAFilterIsRefused() throws Exception {
        observe(listing("butter", 0), 0, "1.50");

        SoftAssertions softly = new SoftAssertions();
        for (String query : List.of("search=%00", "search=%00%00", "search=%20%00%20", "search=%00butter",
                "search=but%00ter", "search=butter%00", "category=%00", "category=%20%00", "category=dairy%00",
                "category=%00dairy", "search=butter&category=%00", "search=%00&category=dairy",
                "search=%00&page=2147483647")) {
            softly.assertThat(mockMvc.perform(get(URI.create("/api/products?" + query))).andReturn().getResponse()
                    .getStatus()).as(query).isEqualTo(400);
        }
        softly.assertAll();
    }

    @Test
    void everyKindOfPageTakesAtMostFourStatementsAndLoadsNoEntity() throws Exception {
        UUID billa = id("INSERT INTO retailer (code, name, website_url) VALUES ('billa', 'BILLA', "
                + "'https://example.org') RETURNING id");
        UUID billaOutlet = id("INSERT INTO outlet (retailer_id, external_code, name, is_default) "
                + "VALUES (?, 'online', 'Online', true) RETURNING id", billa);
        for (int number = 0; number < 21; number++) {
            addProductWithTwoStores(number, billa, billaOutlet);
        }
        // A full page is the one that needs a count of its own.
        long fullPageOfTwentyOne = statementsOf("");
        for (int number = 21; number < 50; number++) {
            addProductWithTwoStores(number, billa, billaOutlet);
        }

        assertThat(statementsOf("")).isEqualTo(fullPageOfTwentyOne);
        for (String query : List.of("", "page=1", "page=2", "page=3", "size=1", "size=50", "size=1&page=49",
                "search=p-&category=dairy&size=5&page=1", "search=nothing", "category=nothing", "page=2147483647")) {
            assertThat(statementsOf(query)).as(query).isBetween(1L, 4L);
        }
    }

    @Test
    void aSortParameterDoesNotChangeTheOrder() throws Exception {
        for (String slug : List.of("b", "c", "a")) {
            product(slug);
        }

        for (String query : List.of("sort=slug,desc", "sort=name,desc", "sort=doesNotExist")) {
            assertThat(slugs(answer(query))).as(query).containsExactly("a", "b", "c");
        }
    }

    @Test
    void theCategoryIsNeitherAPatternNorCaseInsensitive() throws Exception {
        product("butter");
        assertThat(slugs(answer("category=dairy"))).containsExactly("butter");

        for (String category : List.of("%25", "dair_", "dair%25", "Dairy", "DAIRY", "dairy,bread", "d%5Cairy")) {
            JsonNode answer = answer("category=" + category);
            assertThat(answer.get("products").size()).as(category).isZero();
            assertThat(answer.get("totalProducts").asLong()).as(category).isZero();
            assertThat(answer.get("totalPages").asInt()).as(category).isZero();
        }
    }

    @Test
    void aSearchOfOnlyTabsAndLineBreaksMeansNoFilter() throws Exception {
        products(3);

        assertThat(totalOf("search=%09")).isEqualTo(3);
        assertThat(totalOf("search=%0D%0A")).isEqualTo(3);
        // %20 and not +: MockMvc leaves a + in a URI as it is, a servlet container reads it as a space.
        assertThat(totalOf("search=%20%09%20")).isEqualTo(3);
    }

    @Test
    void aCategoryOfOnlyTabsAndLineBreaksMeansNoFilter() throws Exception {
        products(3);

        assertThat(totalOf("search=&category=")).isEqualTo(3);
        assertThat(totalOf("category=%20")).isEqualTo(3);
        assertThat(totalOf("category=%09")).isEqualTo(3);
        assertThat(totalOf("category=%0D%0A")).isEqualTo(3);
    }

    private long totalOf(String query) throws Exception {
        return answer(query).get("totalProducts").asLong();
    }

    @Test
    void theSearchLooksAtTheNameTheSlugAndTheCategoryEachOnItsOwn() throws Exception {
        jdbc.update("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('def', 'Abc', ?, 'WEIGHT')",
                category);
        listing(id("SELECT id FROM product WHERE slug = 'def'"), spar, "778899");

        assertThat(slugs(answer("search=abc"))).containsExactly("def");
        assertThat(slugs(answer("search=DEF"))).containsExactly("def");
        assertThat(slugs(answer("search=DAIRY"))).containsExactly("def");
        // across two columns, the retailer, the url and the article number
        for (String search : List.of("cd", "cDe", "fa", "fd", "spar", "example.org", "778899", "weight")) {
            assertThat(slugs(answer("search=" + search))).as(search).isEmpty();
        }
    }

    @Test
    void theSearchTreatsEveryPunctuationAsItselfThroughHttp() throws Exception {
        jdbc.update("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('marks', ?, ?, 'WEIGHT')",
                "M&M's !~^|[x]{2}?*.+ 100\\% \"a_b\"", category);
        product("plain");

        for (String search : List.of("'", "M&M's", "!", "~", "^", "|", "[x]", "{2}", "?", "*", ".", "+", "\\%", "0\\",
                "\"a_b\"", "%", "_")) {
            mockMvc.perform(get("/api/products").param("search", search))
                    .andExpect(status().isOk())
                    .andExpect(content().json("{\"totalProducts\": 1, \"products\": [{\"slug\": \"marks\"}]}"));
        }
        for (String search : List.of("' OR '1'='1", "' OR 1=1 --", "%%", "__", "p%n", "pl_in", "\\p", "[p]lain",
                "p.ain", "pla*")) {
            mockMvc.perform(get("/api/products").param("search", search))
                    .andExpect(status().isOk())
                    .andExpect(content().json("{\"totalProducts\": 0, \"products\": []}"));
        }
    }

    private void products(int count) {
        for (int number = 0; number < count; number++) {
            product("p-%03d".formatted(number));
        }
    }

    private JsonNode answer(String query) throws Exception {
        return JsonMapper.builder().build().readTree(mockMvc.perform(get(URI.create("/api/products?" + query)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static List<String> slugs(JsonNode answer) {
        List<String> slugs = new ArrayList<>();
        answer.get("products").forEach(entry -> slugs.add(entry.get("slug").asString()));
        return slugs;
    }

    private static String detailOf(MockHttpServletResponse response) throws Exception {
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        if (body.isBlank()) {
            return "";
        }
        JsonNode detail = JsonMapper.builder().build().readTree(body).get("detail");
        return detail == null ? "" : detail.asString();
    }

    private long statementsOf(String query) throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            answer(query);
            assertThat(statistics.getEntityLoadCount()).isZero();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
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
                   "price": %2$s, "unitPrice": null, "observedOn": %3$s,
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
