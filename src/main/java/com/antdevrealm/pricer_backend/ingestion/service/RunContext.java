package com.antdevrealm.pricer_backend.ingestion.service;

import com.antdevrealm.pricer_backend.catalog.dto.ListingDto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

record RunContext(UUID runId, UUID outletId, String outletCode, List<ListingDto> listings, LocalDate observedOn) {
}
