package com.antdevrealm.pricer_backend.trend.dto;

import java.math.BigDecimal;
import java.time.YearMonth;

/** One group's price level in one month, relative to its average in 2020, which is 100. */
public record MonthlyIndexDto(String groupCode, YearMonth month, BigDecimal indexValue) {
}
