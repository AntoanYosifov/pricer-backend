package com.antdevrealm.pricer_backend.ingestion.devhistory;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One invented day. {@code price} is null when the shop has no price that day. */
record DevPrice(LocalDate date, BigDecimal price, BigDecimal regularPrice, boolean onPromotion,
                LocalDate priceReducedSince) {
}
