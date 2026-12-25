package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class BadgePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @Test
    void theCommittedSettingsAreTheAgreedLimits() {
        contextRunner.run(context -> assertThat(context.getBean(BadgeProperties.class).toBadgeThresholds())
                .isEqualTo(new BadgeThresholds(90, 14, new BigDecimal("10"), 3)));
    }

    @Test
    void aLimitThatCannotWorkStopsTheStart() {
        contextRunner.withPropertyValues("pricer.badge.maximum-age-days=0")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessage("maximumAgeDays must be >= 1, was 0"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BadgeProperties.class)
    static class Config {
    }
}
