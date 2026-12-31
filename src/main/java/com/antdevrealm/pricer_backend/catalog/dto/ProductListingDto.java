package com.antdevrealm.pricer_backend.catalog.dto;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;

import java.util.UUID;

/** One product at one retailer. The retailer fields are null for a product that no
 * retailer sells, the price index code for a product without a national food group. */
public record ProductListingDto(
        String slug,
        String name,
        String category,
        UnitType unitType,
        String priceIndexCode,
        UUID retailerProductId,
        String retailerCode,
        String retailerName,
        String url) {
}
