package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

/**
 * The national price level of the product's food group. Without one, only the source is filled and the months are
 * empty. A negative percent means cheaper than a year ago. The newest month is provisional.
 */
public record NationalTrendDto(
        NationalTrendGroupDto group,
        YearMonth latestMonth,
        BigDecimal percentVsYearAgo,
        int baseYear,
        List<NationalTrendMonthDto> months,
        NationalTrendSourceDto source) {
}
