package com.antdevrealm.pricer_backend.catalog.seed;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

// Runners without an order come last, so they find the products already loaded.
@Order(0)
@Component
@ConditionalOnProperty(name = "pricer.seed.enabled", havingValue = "true")
class SeedRunner implements ApplicationRunner {

    static final Resource SEED = new ClassPathResource("seed/products.yaml");

    private final SeedLoader seedLoader;

    SeedRunner(SeedLoader seedLoader) {
        this.seedLoader = seedLoader;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedLoader.load(SEED);
    }
}
