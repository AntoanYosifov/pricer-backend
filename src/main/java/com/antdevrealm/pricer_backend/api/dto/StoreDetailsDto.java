package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The fields of {@link StorePriceDto} plus the history, oldest first. A day we have no observation for is left out. */
public record StoreDetailsDto(
        String retailerCode,
        String retailerName,
        String url,
        BigDecimal price,
        BigDecimal unitPrice,
        LocalDate observedOn,
        BadgeDto badge,
        List<DailyPriceDto> history) {
}
