package com.antdevrealm.pricer_backend.api.controller;

import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.service.ProductListService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/products")
class ProductController {

    private final ProductListService productListService;

    ProductController(ProductListService productListService) {
        this.productListService = productListService;
    }

    @GetMapping
    List<ProductDto> findAll() {
        return productListService.findAll();
    }
}
