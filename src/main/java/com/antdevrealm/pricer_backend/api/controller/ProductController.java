package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.api.dto.NationalTrendDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductPageDto;
import com.antdevrealm.pricer_backend.api.service.NationalTrendService;
import com.antdevrealm.pricer_backend.api.service.ProductService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/products")
class ProductController {

    static final int MAXIMUM_PAGE_SIZE = 100;

    private final ProductService productService;
    private final NationalTrendService nationalTrendService;

    ProductController(ProductService productService, NationalTrendService nationalTrendService) {
        this.productService = productService;
        this.nationalTrendService = nationalTrendService;
    }

    @GetMapping
    ProductPageDto findPage(@RequestParam(defaultValue = "") String search,
                            @RequestParam(defaultValue = "") String category,
                            @RequestParam(defaultValue = "0") int page,
                            @RequestParam(defaultValue = "20") int size) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page must be 0 or higher");
        }
        if (size < 1 || size > MAXIMUM_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "size must be between 1 and " + MAXIMUM_PAGE_SIZE);
        }
        // PostgreSQL can't store this character in a text and refuses the whole query.
        if (search.indexOf('\0') >= 0 || category.indexOf('\0') >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "search and category must not contain a null character");
        }
        return productService.findPage(search, category, page, size);
    }

    @GetMapping("/{slug}")
    ResponseEntity<ProductDetailsDto> findBySlug(@PathVariable String slug) {
        return ResponseEntity.of(productService.findBySlug(slug));
    }

    @GetMapping("/{slug}/national-trend")
    ResponseEntity<NationalTrendDto> findNationalTrend(@PathVariable String slug) {
        return ResponseEntity.of(nationalTrendService.findBySlug(slug));
    }
}
