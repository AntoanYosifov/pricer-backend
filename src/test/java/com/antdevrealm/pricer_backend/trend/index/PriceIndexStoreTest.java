package com.antdevrealm.pricer_backend.trend.index;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Truncate, not rollback: the all-or-nothing tests need the store's own transaction.
@IntegrationTest
class PriceIndexStoreTest {

    private static final YearMonth OCTOBER = YearMonth.of(2026, 10);
    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);
    private static final PriceIndexGroupDto BUTTER = new PriceIndexGroupDto("01152", "Butter");
    private static final PriceIndexGroupDto CHEESE = new PriceIndexGroupDto("01145", "Käse");

    @Autowired
    PriceIndexStore store;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE price_index, price_index_group");
    }

    private static MonthlyIndexDto value(PriceIndexGroupDto group, YearMonth month, String value) {
        return new MonthlyIndexDto(group.code(), month, new BigDecimal(value));
    }

    private List<String> storedRows() {
        return jdbc.queryForList("""
                SELECT g.code || ' ' || g.name || ' ' || i.month || ' ' || i.index_value
                FROM price_index i JOIN price_index_group g ON g.id = i.price_index_group_id
                ORDER BY g.code, i.month""", String.class);
    }

    @Test
    void anEmptyStoreHasNoNewestMonth() {
        assertThat(store.findNewestMonth()).isEmpty();
    }

    @Test
    void eachValueIsStoredWithItsGroupAndTheFirstDayOfItsMonth() {
        store.replaceAll(List.of(BUTTER, CHEESE), List.of(value(BUTTER, NOVEMBER, "103.45678"),
                value(BUTTER, OCTOBER, "104.1"), value(CHEESE, OCTOBER, "129")));

        assertThat(storedRows()).containsExactly("01145 Käse 2026-10-01 129.00000",
                "01152 Butter 2026-10-01 104.10000", "01152 Butter 2026-11-01 103.45678");
        assertThat(store.findNewestMonth()).contains(NOVEMBER);
    }

    @Test
    void aNewFileReplacesRevisedValuesAndNames() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1")));

        PriceIndexGroupDto renamedButter = new PriceIndexGroupDto("01152", "Butter neu");
        List<MonthlyIndexDto> revised = List.of(value(BUTTER, OCTOBER, "3"), value(BUTTER, NOVEMBER, "4"));
        store.replaceAll(List.of(renamedButter), revised);
        store.replaceAll(List.of(renamedButter), revised);

        assertThat(storedRows()).containsExactly("01152 Butter neu 2026-10-01 3.00000",
                "01152 Butter neu 2026-11-01 4.00000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_index_group", Integer.class)).isOne();
    }

    @Test
    void fewerValuesThanStoredAreRefused() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1"), value(BUTTER, NOVEMBER, "2")));
        List<String> before = storedRows();

        assertThatThrownBy(() -> store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, NOVEMBER, "9"))))
                .hasMessageContaining("1 values").hasMessageContaining("2 are stored");
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void aFileOfTheSameSizeThatLostAStoredMonthOrGroupIsRefused() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1"), value(BUTTER, NOVEMBER, "2")));
        List<String> before = storedRows();

        assertThatThrownBy(() -> store.replaceAll(List.of(BUTTER),
                List.of(value(BUTTER, NOVEMBER, "2"), value(BUTTER, NOVEMBER.plusMonths(1), "3"))))
                .hasMessageContaining("lacks 1 ").hasMessageContaining("01152 2026-10");
        assertThatThrownBy(() -> store.replaceAll(List.of(CHEESE),
                List.of(value(CHEESE, OCTOBER, "1"), value(CHEESE, NOVEMBER, "2"))))
                .hasMessageContaining("lacks 2 ").hasMessageContaining("01152 2026-10");
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void aFailedReplacementKeepsTheOldValues() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1")));
        List<String> before = storedRows();

        for (List<MonthlyIndexDto> broken : List.of(
                List.of(value(BUTTER, OCTOBER, "5"), value(BUTTER, OCTOBER, "6")),
                List.of(value(BUTTER, OCTOBER, "5"), value(CHEESE, OCTOBER, "6")),
                List.of(value(BUTTER, OCTOBER, "5"), value(BUTTER, NOVEMBER, "0")))) {
            assertThatThrownBy(() -> store.replaceAll(List.of(BUTTER), broken)).isInstanceOf(DataAccessException.class);
            assertThat(storedRows()).isEqualTo(before);
        }
    }

    @Test
    void theDatabaseRefusesAMonthThatIsNotItsFirstDay() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1")));

        assertThatThrownBy(() -> jdbc.update("UPDATE price_index SET month = DATE '2026-10-02'"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("ck_price_index_month_first_day");
    }

    // ---- adversarial additions (qa-tester, issue #66) ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            uq_price_index_group_code | INSERT INTO price_index_group (code, name) VALUES ('01152', 'again')
            uq_price_index_group_month | INSERT INTO price_index (price_index_group_id, month, index_value) SELECT price_index_group_id, month, 2 FROM price_index
            ck_price_index_value_positive | UPDATE price_index SET index_value = 0
            ck_price_index_value_positive | UPDATE price_index SET index_value = -1
            fk_price_index_group | DELETE FROM price_index_group
            column "code" | UPDATE price_index_group SET code = NULL
            column "name" | UPDATE price_index_group SET name = NULL
            column "month" | UPDATE price_index SET month = NULL
            column "index_value" | UPDATE price_index SET index_value = NULL
            column "price_index_group_id" | UPDATE price_index SET price_index_group_id = NULL
            """)
    void theDatabaseEnforcesItsOwnRules(String reason, String sql) {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1")));
        List<String> before = storedRows();

        assertThatThrownBy(() -> jdbc.update(sql)).isInstanceOf(DataAccessException.class)
                .hasMessageContaining(reason);
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void aRefusedSmallerFileChangesNeitherNamesNorGroups() {
        store.replaceAll(List.of(BUTTER), List.of(value(BUTTER, OCTOBER, "1"), value(BUTTER, NOVEMBER, "2")));

        assertThatThrownBy(() -> store.replaceAll(
                List.of(new PriceIndexGroupDto("01152", "Butter neu"), CHEESE),
                List.of(value(CHEESE, OCTOBER, "9"))))
                .hasMessageContaining("2 are stored");

        assertThat(jdbc.queryForList("SELECT code || ' ' || name FROM price_index_group", String.class))
                .containsExactly("01152 Butter");
    }

    @Test
    void aFileTheSizeOfTheRealOneIsStoredAndReplaced() {
        List<PriceIndexGroupDto> groups = IntStream.range(0, 200)
                .mapToObj(number -> new PriceIndexGroupDto("01%03d".formatted(number), "Gruppe " + number))
                .toList();
        List<MonthlyIndexDto> values = groups.stream()
                .flatMap(group -> IntStream.range(0, 72)
                        .mapToObj(offset -> value(group, YearMonth.of(2021, 1).plusMonths(offset), "100.50000")))
                .toList();

        store.replaceAll(groups, values);
        store.replaceAll(groups, values);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_index", Integer.class)).isEqualTo(14_400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_index_group", Integer.class)).isEqualTo(200);
        assertThat(store.findNewestMonth()).contains(YearMonth.of(2026, 12));
    }
}
