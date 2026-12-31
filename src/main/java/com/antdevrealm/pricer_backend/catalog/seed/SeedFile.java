package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;

import java.util.List;
import java.util.Map;

record SeedFile(List<Retailer> retailers, List<Product> products) {

    record Retailer(String code, String name, String websiteUrl, List<Outlet> outlets) {
    }

    // Boolean, not boolean: a missing is_default must surface as null, not default to false.
    record Outlet(String externalCode, String name, Boolean isDefault) {
    }

    record Product(String slug, String name, UnitType unitType, String category, String priceIndexCode,
                   Map<String, Listing> retailers) {
    }

    record Listing(String externalId, String url) {
    }
}
