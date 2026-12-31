package com.antdevrealm.pricer_backend.trend.statistikaustria;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;

import java.util.List;

/** Every value's group is in the list of groups, and every group has at least one value. */
public record StatistikAustriaResponse(List<PriceIndexGroupDto> priceIndexGroupDtos,
                                       List<MonthlyIndexDto> monthlyIndexDtos) {
}
