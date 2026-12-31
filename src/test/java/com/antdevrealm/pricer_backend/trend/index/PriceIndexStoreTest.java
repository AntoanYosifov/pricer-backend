package com.antdevrealm.pricer_backend.trend.index;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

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
    void aNewFileReplacesRevisedValuesNamesAndGroups() {
        store.replaceAll(List.of(BUTTER, CHEESE), List.of(value(BUTTER, OCTOBER, "1"), value(CHEESE, OCTOBER, "2")));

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
}
