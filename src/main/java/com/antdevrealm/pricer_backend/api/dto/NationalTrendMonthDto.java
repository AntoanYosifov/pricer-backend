package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.YearMonth;

/** The index is relative to the average of the base year, which is 100. It is not a price in euros. */
public record NationalTrendMonthDto(YearMonth month, BigDecimal index) {
}
