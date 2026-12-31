package com.antdevrealm.pricer_backend.trend.devhistory;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Replaces the national price index with an invented one that ends last month. It runs after the invented
 * prices, which stop the start in any database but the dev one, so the real index is never touched.
 */
@Component
@Profile("dev")
@Order(2)
class DevTrendSeeder implements ApplicationRunner {

    /** Mineral water has no values, so that a page can show a product without a trend. */
    static final String GROUP_WITHOUT_VALUES = "01250";
    static final int MONTHS = 71;

    private static final Logger log = LoggerFactory.getLogger(DevTrendSeeder.class);

    private final JdbcTemplate jdbc;
    private final PriceIndexStore priceIndexStore;
    private final Clock clock;

    DevTrendSeeder(JdbcTemplate jdbc, PriceIndexStore priceIndexStore, Clock clock) {
        this.jdbc = jdbc;
        this.priceIndexStore = priceIndexStore;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // The store refuses to shrink the index, and a shorter product list would.
        jdbc.update("DELETE FROM price_index");
        YearMonth lastMonth = YearMonth.now(clock).minusMonths(1);
        List<PriceIndexGroupDto> priceIndexGroupDtos = jdbc.queryForList(
                        "SELECT DISTINCT price_index_code FROM product WHERE price_index_code IS NOT NULL", String.class)
                .stream()
                .map(code -> new PriceIndexGroupDto(code, "Erfundene Gruppe " + code))
                .toList();
        List<MonthlyIndexDto> monthlyIndexDtos = priceIndexGroupDtos.stream()
                .map(PriceIndexGroupDto::code)
                .filter(code -> !code.equals(GROUP_WITHOUT_VALUES))
                .flatMap(code -> IntStream.range(0, MONTHS)
                        .mapToObj(month -> new MonthlyIndexDto(code, lastMonth.minusMonths(MONTHS - 1L - month),
                                indexAt(code, month))))
                .toList();
        priceIndexStore.replaceAll(priceIndexGroupDtos, monthlyIndexDtos);
        log.info("Dev trend: {} invented values for {} food groups, up to {}", monthlyIndexDtos.size(),
                priceIndexGroupDtos.size(), lastMonth);
    }

    /** Starts at 100 and moves steadily, up or down depending on the group, with a small wave over the year. */
    private static BigDecimal indexAt(String code, int month) {
        int tenthsPerMonth = Math.floorMod(code.hashCode(), 9) - 2;
        int seasonalTenths = 6 - Math.abs(month % 12 - 6);
        return BigDecimal.valueOf(1000L + (long) tenthsPerMonth * month + seasonalTenths, 1);
    }
}
