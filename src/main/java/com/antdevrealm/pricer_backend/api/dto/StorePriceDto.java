package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A null price with a date means the product was unavailable that day; without a date we have no recent observation. */
public record StorePriceDto(
        String retailerCode,
        String retailerName,
        String url,
        BigDecimal price,
        LocalDate observedOn,
        BadgeDto badge) {
}
