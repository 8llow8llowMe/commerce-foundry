package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SupportAutomaticResolutionMetricsPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @EnableConfigurationProperties(SupportAutomaticResolutionMetricsProperties.class)
    static class Config {
    }

    @Test
    void anUnsetOrEmptyDateDisablesTheObservation() {
        runner.run(context -> assertThat(context).hasNotFailed().getBean(SupportAutomaticResolutionMetricsProperties.class)
            .isEqualTo(new SupportAutomaticResolutionMetricsProperties(null)));
        // application.yml 의 기본값은 빈 문자열이다
        runner.withPropertyValues("support.metrics.automatic-resolution.evidence-from=")
            .run(context -> assertThat(context).hasNotFailed().getBean(SupportAutomaticResolutionMetricsProperties.class)
                .isEqualTo(new SupportAutomaticResolutionMetricsProperties(null)));
    }

    @Test
    void bindsAnIsoDate() {
        runner.withPropertyValues("support.metrics.automatic-resolution.evidence-from=2026-12-08")
            .run(context -> assertThat(context).hasNotFailed().getBean(SupportAutomaticResolutionMetricsProperties.class)
                .isEqualTo(new SupportAutomaticResolutionMetricsProperties(LocalDate.of(2026, 12, 8))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-01", "12/08/2026", "yes"})
    void rejectsAnInvalidDateAtStartup(String value) {
        runner.withPropertyValues("support.metrics.automatic-resolution.evidence-from=" + value).run(context -> assertThat(context).hasFailed());
    }
}
