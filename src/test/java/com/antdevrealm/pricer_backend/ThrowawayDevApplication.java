package com.antdevrealm.pricer_backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Starts the real app with the {@code dev} profile and its invented prices, on a database that is gone when the app
 * stops. Needs Docker but no credentials: {@code ./gradlew bootTestRun}.
 */
class ThrowawayDevApplication {

    public static void main(String[] args) {
        SpringApplication.from(PricerBackendApplication::main)
                .with(ThrowawayDatabase.class)
                .withAdditionalProfiles("dev")
                .run(args);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ThrowawayDatabase {

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            // The dev profile refuses a database with any other name.
            return new PostgreSQLContainer("postgres:17-alpine").withDatabaseName("pricer_dev");
        }
    }
}
