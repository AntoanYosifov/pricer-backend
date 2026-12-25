package com.antdevrealm.pricer_backend.catalog.dto;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;

import java.util.UUID;

/** One product at one retailer. The retailer fields are null for a product that no retailer sells. */
public record ProductListingDto(
        String slug,
        String name,
        String category,
        UnitType unitType,
        UUID retailerProductId,
        String retailerCode,
        String retailerName,
        String url) {
}
