package com.antdevrealm.pricer_backend.trend.run;

import com.antdevrealm.pricer_backend.trend.service.PriceIndexImportService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "pricer.price-index.enabled", havingValue = "true")
// The property alone isn't enough: PRICER_PRICE_INDEX_ENABLED in the environment beats the dev profile's file.
@Profile("!dev")
public class PriceIndexSchedule {

    private final PriceIndexImportService priceIndexImportService;

    public PriceIndexSchedule(PriceIndexImportService priceIndexImportService) {
        this.priceIndexImportService = priceIndexImportService;
    }

    /** Counted from the start of the app, not at a fixed hour: the laptop may be asleep at any given one. */
    @Scheduled(initialDelayString = "${pricer.price-index.initial-delay}", fixedDelayString = "${pricer.price-index.interval}")
    public void runDaily() {
        priceIndexImportService.run();
    }
}
