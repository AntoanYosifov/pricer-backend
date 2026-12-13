package com.antdevrealm.pricer_backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PricerBackendApplication {
    public static void main(String[] args) {
        SpringApplication.run(PricerBackendApplication.class, args);
    }
}
