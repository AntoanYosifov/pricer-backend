package com.antdevrealm.pricer_backend.api.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** Written from issue #53: an invalid value of any of the four limits stops the app at startup. */
class BadgePropertiesContractTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @ParameterizedTest
    @CsvSource({
            "window-days, 0, windowDays",
            "window-days, -90, windowDays",
            "minimum-days, 0, minimumDays",
            "minimum-days, -14, minimumDays",
            "band-percent, -10, bandPercent",
            "maximum-age-days, -1, maximumAgeDays"})
    void aNumberOutOfRangeStopsTheStartAndNamesTheLimit(String key, String value, String field) {
        contextRunner.withPropertyValues("pricer.badge." + key + "=" + value)
                .run(context -> assertThat(context).getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining(field));
    }

    @ParameterizedTest
    @CsvSource({
            "window-days, ninety",
            "minimum-days, 1.5",
            "band-percent, '10%'",
            "maximum-age-days, three"})
    void anUnreadableValueStopsTheStartAndNamesTheKey(String key, String value) {
        contextRunner.withPropertyValues("pricer.badge." + key + "=" + value)
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("pricer.badge." + key));
    }

    @ParameterizedTest
    @CsvSource({
            "window-days, pricer.badge.window-days",
            "minimum-days, pricer.badge.minimum-days",
            "band-percent, bandPercent",
            "maximum-age-days, pricer.badge.maximum-age-days"})
    void anEmptiedValueStopsTheStart(String key, String named) {
        contextRunner.withPropertyValues("pricer.badge." + key + "=")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining(named));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(BadgeProperties.class)
    static class Config {
    }
}
