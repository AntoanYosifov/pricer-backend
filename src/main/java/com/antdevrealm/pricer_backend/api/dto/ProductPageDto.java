package com.antdevrealm.pricer_backend.api.dto;

import java.util.List;

/** Pages count from 0. The totals cover every product that matches the search, not only this page. */
public record ProductPageDto(List<ProductDto> products, int page, int size, long totalProducts, int totalPages) {
}
