package com.antdevrealm.pricer_backend.ingestion.run;

import com.antdevrealm.pricer_backend.ingestion.service.SparPriceIngestionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "pricer.ingestion.spar.enabled", havingValue = "true")
public class SparPriceSchedule {

    static final String ZONE = "Europe/Vienna";

    private final SparPriceIngestionService sparPriceIngestionService;

    public SparPriceSchedule(SparPriceIngestionService sparPriceIngestionService) {
        this.sparPriceIngestionService = sparPriceIngestionService;
    }

    @Scheduled(cron = "${pricer.ingestion.spar.cron}", zone = ZONE)
    public void runDaily() {
        sparPriceIngestionService.run();
    }
}
