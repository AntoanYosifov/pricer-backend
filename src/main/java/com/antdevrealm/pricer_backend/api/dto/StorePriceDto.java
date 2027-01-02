package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A null price with a date means the product was unavailable that day; without a date we have no recent observation.
 * The unit price is for 1 kg, 1 l or 1 piece, as the product's unit type says, and null when the store gives none.
 */
public record StorePriceDto(
        String retailerCode,
        String retailerName,
        String url,
        BigDecimal price,
        BigDecimal unitPrice,
        LocalDate observedOn,
        BadgeDto badge) {
}
