package com.antdevrealm.pricer_backend.price.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** One stored day of one listing. A null price means the product was unavailable that day. */
public record ObservedPriceDto(
        UUID retailerProductId,
        LocalDate observedOn,
        BigDecimal price,
        BigDecimal regularPrice,
        Boolean onPromotion,
        LocalDate priceReducedSince) {
}
