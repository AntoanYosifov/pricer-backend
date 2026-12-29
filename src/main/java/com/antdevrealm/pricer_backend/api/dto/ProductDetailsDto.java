package com.antdevrealm.pricer_backend.api.dto;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;

import java.util.List;

public record ProductDetailsDto(String slug, String name, String category, UnitType unitType,
                                List<StoreDetailsDto> stores) {
}
