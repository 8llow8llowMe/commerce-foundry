package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class SupportRecontactMetricsPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SupportRecontactMetricsProperties.class)
    static class Config {
    }

    @Test
    void defaultsToDisabledWithASevenDayWindow() {
        runner.run(context -> assertThat(context).hasNotFailed().getBean(SupportRecontactMetricsProperties.class)
            .isEqualTo(new SupportRecontactMetricsProperties(false, 7)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 30})
    void acceptsTheBoundaries(int days) {
        runner.withPropertyValues("support.metrics.recontact.enabled=true", "support.metrics.recontact.observation-days=" + days)
            .run(context -> assertThat(context).hasNotFailed().getBean(SupportRecontactMetricsProperties.class)
                .isEqualTo(new SupportRecontactMetricsProperties(true, days)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 31, -1})
    void refusesToStartOutsideOneToThirtyDays(int days) {
        runner.withPropertyValues("support.metrics.recontact.observation-days=" + days)
            .run(context -> assertThat(context).hasFailed().getFailure().rootCause().hasMessageContaining("observationDays"));
    }
}
