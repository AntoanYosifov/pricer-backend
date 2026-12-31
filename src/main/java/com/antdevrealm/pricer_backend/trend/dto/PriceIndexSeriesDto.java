package com.antdevrealm.pricer_backend.trend.dto;

import java.util.List;

/** One food group with its monthly values, oldest first and never empty. */
public record PriceIndexSeriesDto(PriceIndexGroupDto priceIndexGroupDto, List<MonthlyIndexDto> monthlyIndexDtos) {
}
