package com.antdevrealm.pricer_backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Vienna");

    @Bean
    Clock clock() {
        return Clock.system(BUSINESS_ZONE);
    }
}
