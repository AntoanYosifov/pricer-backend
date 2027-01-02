package com.antdevrealm.pricer_backend.price.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One stored day of one listing. A null price means the product was unavailable that day. The source unit price is the
 * store's own claim, such as 5.56 per 1 kg, and is null when it makes none.
 */
public record ObservedPriceDto(
        UUID retailerProductId,
        LocalDate observedOn,
        BigDecimal price,
        Boolean onPromotion,
        BigDecimal sourceUnitPrice,
        BigDecimal sourceUnitQuantity,
        String sourceUnit) {
}
