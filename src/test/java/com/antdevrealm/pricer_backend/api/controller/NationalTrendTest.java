package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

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
                       "url": "https://data.statistik.gv.at", "license": "CC BY 4.0"}""";
    private static final String NO_TREND = """
            {"group": null, "latestMonth": null, "percentVsYearAgo": null, "months": [], %s}""".formatted(SOURCE);

    @Autowired
    WebApplicationContext webApplicationContext;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PriceIndexStore priceIndexStore;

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
                 "percentVsYearAgo": -11.7,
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
}
