package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.service.ProductService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/products")
class ProductController {

    private final ProductService productService;

    ProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping
    List<ProductDto> findAll() {
        return productService.findAll();
    }

    @GetMapping("/{slug}")
    ResponseEntity<ProductDetailsDto> findBySlug(@PathVariable String slug) {
        return ResponseEntity.of(productService.findBySlug(slug));
    }
}
