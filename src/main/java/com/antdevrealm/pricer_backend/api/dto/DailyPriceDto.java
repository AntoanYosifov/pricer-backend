package com.antdevrealm.pricer_backend.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A null price means the product was unavailable that day; a null promotion flag means the store didn't say. */
public record DailyPriceDto(LocalDate observedOn, BigDecimal price, Boolean onPromotion) {
}
