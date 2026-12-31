package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.api.service.NationalTrendService;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.YearMonth;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
@Transactional
class NationalTrendTest {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);
    private static final String SOURCE = """
            "source": {"text": "Datenquelle: Statistik Austria - data.statistik.gv.at",
                       "url": "https://data.statistik.gv.at/web/meta.jsp?dataset=OGD_vpi20c18_VPI_2020COICOP18_1",
                       "license": "CC BY 4.0", "licenseUrl": "https://creativecommons.org/licenses/by/4.0/",
                       "note": "The change against a year ago is our own calculation."}""";
    private static final String NO_TREND = """
            {"group": null, "latestMonth": null, "percentVsYearAgo": null, "baseYear": 2020, "months": [], %s}""".formatted(SOURCE);

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PriceIndexStore priceIndexStore;
    @Autowired
    ProductRepository productRepo;
    @Autowired
    DataSource dataSource;
    @Autowired
    EntityManagerFactory entityManagerFactory;

    MockMvc mockMvc;

    @BeforeEach
    void insertProducts() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        jdbc.execute("""
                WITH c AS (INSERT INTO category (slug) VALUES ('c') RETURNING id)
                INSERT INTO product (slug, name, category_id, unit_type, price_index_code, removed_from_seed_at)
                SELECT slug, slug, c.id, 'WEIGHT', code, removed FROM c, (VALUES
                    ('butter', '01152', NULL::timestamptz), ('no-group', NULL, NULL), ('no-values', '01250', NULL),
                    ('removed', '01152', now())) AS p (slug, code, removed)""");
    }

    private void store(MonthlyIndexDto... monthlyIndexDtos) {
        priceIndexStore.replaceAll(List.of(new PriceIndexGroupDto("01145", "Käse"),
                new PriceIndexGroupDto("01152", "Butter und Fette")), List.of(monthlyIndexDtos));
    }

    private static MonthlyIndexDto butter(YearMonth month, String indexValue) {
        return new MonthlyIndexDto("01152", month, new BigDecimal(indexValue));
    }

    private ResultActions getTrend(String slug) throws Exception {
        return mockMvc.perform(get("/api/products/{slug}/national-trend", slug));
    }

    @Test
    void theAnswerHasTheAgreedShapeOldestMonthFirst() throws Exception {
        store(butter(NOVEMBER, "103.4"), butter(NOVEMBER.minusYears(1), "117.1"),
                new MonthlyIndexDto("01145", NOVEMBER, new BigDecimal("150")));

        getTrend("butter").andExpect(status().isOk()).andExpect(content().json("""
                {"group": {"code": "01152", "name": "Butter und Fette"}, "latestMonth": "2026-11",
                 "percentVsYearAgo": -11.7, "baseYear": 2020,
                 "months": [{"month": "2025-11", "index": 117.1}, {"month": "2026-11", "index": 103.4}], %s}"""
                .formatted(SOURCE), STRICT));
    }

    @ParameterizedTest
    @CsvSource({"100, 100, 0.0", "100, 102.25, 2.3", "100, 97.75, -2.3", "100, 97.76, -2.2", "3, 4, 33.3", "80, 160, 100.0"})
    void theYearlyChangeIsRoundedHalfUpToOneDecimal(String yearAgo, String newest, double percent) throws Exception {
        store(butter(NOVEMBER.minusYears(1), yearAgo), butter(NOVEMBER, newest));

        getTrend("butter").andExpect(jsonPath("$.percentVsYearAgo").value(percent));
    }

    @Test
    void withoutTheSameMonthAYearEarlierThereIsNoYearlyChange() throws Exception {
        store(butter(NOVEMBER.minusMonths(11), "90"), butter(NOVEMBER.minusMonths(13), "95"), butter(NOVEMBER, "100"));

        getTrend("butter").andExpect(jsonPath("$.percentVsYearAgo").isEmpty())
                .andExpect(jsonPath("$.months.length()").value(3))
                .andExpect(jsonPath("$.latestMonth").value("2026-11"));
    }

    @Test
    void atMostFiveYearsAndTheSameMonthBeforeThemAreShown() throws Exception {
        store(IntStream.range(0, 70).mapToObj(monthsAgo -> butter(NOVEMBER.minusMonths(monthsAgo), "100"))
                .toArray(MonthlyIndexDto[]::new));

        getTrend("butter").andExpect(jsonPath("$.months.length()").value(61))
                .andExpect(jsonPath("$.months[0].month").value("2021-11"))
                .andExpect(jsonPath("$.months[60].month").value("2026-11"));
    }

    @ParameterizedTest
    @CsvSource({"no-group", "no-values"})
    void aProductWithoutATrendStillAnswersWithTheSource(String slug) throws Exception {
        store(butter(NOVEMBER, "100"));

        getTrend(slug).andExpect(status().isOk()).andExpect(content().json(NO_TREND, STRICT));
    }

    @ParameterizedTest
    @CsvSource({"removed", "unknown"})
    void aProductThatIsNotTrackedAnswers404(String slug) throws Exception {
        store(butter(NOVEMBER, "100"));

        getTrend(slug).andExpect(status().isNotFound());
    }

    // ---- adversarial additions (qa-tester, issue #67) ----

    private static MonthlyIndexDto cheese(YearMonth month, String indexValue) {
        return new MonthlyIndexDto("01145", month, new BigDecimal(indexValue));
    }

    /** The index knows the group, but has no value for it: not the same as a code it has never heard of. */
    @Test
    void aGroupThatExistsWithoutAnyValueIsNoTrend() throws Exception {
        store(cheese(NOVEMBER, "100"), cheese(NOVEMBER.minusYears(1), "90"));

        getTrend("butter").andExpect(status().isOk()).andExpect(content().json(NO_TREND, STRICT));
    }

    @Test
    void anEmptyIndexIsNoTrend() throws Exception {
        getTrend("butter").andExpect(status().isOk()).andExpect(content().json(NO_TREND, STRICT));
    }

    @Test
    void anotherGroupNeitherSetsTheLatestMonthNorFillsTheMissingYearAgo() throws Exception {
        store(butter(NOVEMBER.minusMonths(1), "110"), cheese(NOVEMBER, "200"), cheese(NOVEMBER.minusMonths(13), "50"));

        getTrend("butter").andExpect(jsonPath("$.latestMonth").value("2026-10"))
                .andExpect(jsonPath("$.percentVsYearAgo").isEmpty())
                .andExpect(jsonPath("$.months.length()").value(1));
    }

    @Test
    void theYearlyChangeIsTakenFromTheGroupsOwnNewestMonthAcrossAYearBoundary() throws Exception {
        YearMonth january = YearMonth.of(2026, 1);
        store(butter(january.minusYears(2), "10"), butter(january.minusYears(1), "100"), butter(january, "110"),
                cheese(NOVEMBER, "200"));

        getTrend("butter").andExpect(jsonPath("$.latestMonth").value("2026-01"))
                .andExpect(jsonPath("$.percentVsYearAgo").value(10.0))
                .andExpect(jsonPath("$.months[0].month").value("2024-01"))
                .andExpect(jsonPath("$.months[1].month").value("2025-01"))
                .andExpect(jsonPath("$.months[2].month").value("2026-01"));
    }

    /**
     * The exact change is a hair inside 2.25 (or -2.25), so it must round towards zero. Rounding an intermediate
     * result first would push it over the half. All values have one decimal, as published.
     */
    @ParameterizedTest
    @CsvSource({"40899.9, 2.2", "39100.1, -2.2", "40900.1, 2.3", "39099.9, -2.3"})
    void theYearlyChangeIsRoundedOnlyOnce(String newest, double percent) throws Exception {
        store(butter(NOVEMBER.minusYears(1), "40000.0"), butter(NOVEMBER, newest));

        getTrend("butter").andExpect(jsonPath("$.percentVsYearAgo").value(percent));
    }

    @ParameterizedTest
    @CsvSource({"999.6, 1000.0, 0.0", "1000.0, 999.6, 0.0", "2000.0, 1999.0, -0.1", "2000.0, 2001.0, 0.1"})
    void aTinyChangeIsRoundedToZeroOrToOneTenth(String yearAgo, String newest, double percent) throws Exception {
        store(butter(NOVEMBER.minusYears(1), yearAgo), butter(NOVEMBER, newest));

        getTrend("butter").andExpect(jsonPath("$.percentVsYearAgo").value(percent));
    }

    /** The file carries five decimals. Whatever is shown, a reader must be able to redo the sum from the answer. */
    @Test
    void theYearlyChangeAgreesWithTheMonthsShownInTheSameAnswer() throws Exception {
        store(butter(NOVEMBER.minusYears(1), "100.04999"), butter(NOVEMBER, "102.30000"));

        String body = getTrend("butter").andReturn().getResponse().getContentAsString();

        BigDecimal yearAgo = new BigDecimal(JsonPath.read(body, "$.months[0].index").toString());
        BigDecimal newest = new BigDecimal(JsonPath.read(body, "$.months[1].index").toString());
        assertThat(yearAgo).as("shown as stored, not rounded").isEqualByComparingTo("100.04999");
        BigDecimal fromTheMonths = newest.subtract(yearAgo).multiply(new BigDecimal("100"))
                .divide(yearAgo, 1, RoundingMode.HALF_UP);
        assertThat(new BigDecimal(JsonPath.read(body, "$.percentVsYearAgo").toString()))
                .isEqualByComparingTo(fromTheMonths);
    }

    /** Compared as text, because 100, 100.00000 and 1E+2 are the same number to a JSON comparison. */
    @Test
    void theIndexIsWrittenWithoutPaddedZerosOrAnExponent() throws Exception {
        store(butter(NOVEMBER.minusMonths(1), "100.00000"), butter(NOVEMBER, "103.40000"));

        assertThat(getTrend("butter").andReturn().getResponse().getContentAsString())
                .contains("\"index\":100}").contains("\"index\":103.4}");
    }

    /** The database allows any positive value, so the smallest ones must not break the answer. */
    @Test
    void aValueThatIsPositiveButBelowOneTenthStillAnswers() throws Exception {
        store(butter(NOVEMBER.minusYears(1), "0.04"), butter(NOVEMBER, "100"));

        getTrend("butter").andExpect(status().isOk()).andExpect(jsonPath("$.months.length()").value(2));
    }

    /** "Five years and the same month before them" is a span of time, not a number of rows. */
    @Test
    void aGapInTheSeriesDoesNotBringInAMonthOlderThanFiveYears() throws Exception {
        store(IntStream.range(0, 70).filter(monthsAgo -> monthsAgo != 30)
                .mapToObj(monthsAgo -> butter(NOVEMBER.minusMonths(monthsAgo), "100"))
                .toArray(MonthlyIndexDto[]::new));

        getTrend("butter").andExpect(jsonPath("$.months[0].month").value("2021-11"))
                .andExpect(jsonPath("$.months.length()").value(60));
    }

    @Test
    void theFiveYearsEndAtTheNewestStoredMonthNotAtToday() throws Exception {
        YearMonth longAgo = YearMonth.of(2024, 3);
        store(IntStream.range(0, 70).mapToObj(monthsAgo -> butter(longAgo.minusMonths(monthsAgo), "100"))
                .toArray(MonthlyIndexDto[]::new));

        getTrend("butter").andExpect(jsonPath("$.latestMonth").value("2024-03"))
                .andExpect(jsonPath("$.months.length()").value(61))
                .andExpect(jsonPath("$.months[0].month").value("2019-03"))
                .andExpect(jsonPath("$.months[60].month").value("2024-03"));
    }

    @ParameterizedTest
    @CsvSource({"BUTTER", "butte_", "butte%", "'butter '"})
    void onlyTheExactSlugFindsAProduct(String slug) throws Exception {
        store(butter(NOVEMBER, "100"));

        getTrend(slug).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @CsvSource({"butter, 1", "butter, 61", "no-group, 61", "no-values, 61", "removed, 61", "unknown, 61"})
    void atMostTwoStatementsAreRunAndNoEntityIsLoaded(String slug, int storedMonths) {
        store(IntStream.range(0, storedMonths).mapToObj(monthsAgo -> butter(NOVEMBER.minusMonths(monthsAgo), "100"))
                .toArray(MonthlyIndexDto[]::new));
        AtomicInteger jdbcStatements = new AtomicInteger();
        NationalTrendService service = serviceCountingJdbcStatements(jdbcStatements);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            productRepo.count();
            assertThat(statistics.getPrepareStatementCount()).as("the Hibernate counter counts").isOne();
            statistics.clear();

            service.findBySlug(slug);

            assertThat(statistics.getPrepareStatementCount() + jdbcStatements.get()).isBetween(1L, 2L);
            assertThat(statistics.getEntityLoadCount()).isZero();
        } finally {
            statistics.setStatisticsEnabled(wasEnabled);
        }
    }

    /** The application's own repository, and a store whose statements are counted inside the test transaction. */
    private NationalTrendService serviceCountingJdbcStatements(AtomicInteger statements) {
        DataSource counting = new DelegatingDataSource(new TransactionAwareDataSourceProxy(dataSource)) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection connection = super.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, arguments) -> {
                            if (method.getName().startsWith("prepare") || method.getName().equals("createStatement")) {
                                statements.incrementAndGet();
                            }
                            try {
                                return method.invoke(connection, arguments);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
            }
        };
        return new NationalTrendService(productRepo, new PriceIndexStore(new NamedParameterJdbcTemplate(counting)));
    }

    /** The trend has its own address: what the list and the details answer, badge included, must not move with it. */
    @Test
    void theProductListAndDetailsDoNotChangeWithTheTrend() throws Exception {
        jdbc.execute("UPDATE product SET price_index_code = NULL");
        insertThirtyDaysOfButterPrices();
        String list = body("/api/products");
        String details = body("/api/products/butter");
        assertThat(list).contains("\"badge\"");
        assertThat(details).contains("\"badge\"");

        jdbc.execute("UPDATE product SET price_index_code = '01152' WHERE slug = 'butter'");
        store(butter(NOVEMBER.minusYears(1), "500"), butter(NOVEMBER, "10"));

        getTrend("butter").andExpect(jsonPath("$.percentVsYearAgo").value(-98.0));
        assertThat(body("/api/products")).isEqualTo(list);
        assertThat(body("/api/products/butter")).isEqualTo(details);
    }

    private String body(String url) throws Exception {
        return mockMvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private void insertThirtyDaysOfButterPrices() {
        jdbc.execute("""
                WITH r AS (INSERT INTO retailer (code, name, website_url)
                           VALUES ('qa', 'QA', 'https://example.org') RETURNING id),
                     o AS (INSERT INTO outlet (retailer_id, external_code, name, is_default)
                           SELECT id, '1', 'QA', true FROM r RETURNING id),
                     rp AS (INSERT INTO retailer_product (retailer_id, product_id, external_id, url)
                            SELECT r.id, p.id, '1', 'https://example.org/p' FROM r, product p
                            WHERE p.slug = 'butter' RETURNING id)
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT rp.id, o.id, CURRENT_DATE - day, now(), 'OK', 2.00 FROM rp, o, generate_series(0, 29) AS day""");
    }
}
