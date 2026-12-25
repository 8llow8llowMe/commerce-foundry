package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ContributionMarginReportExecutionGateTest {

    /** 값 변환은 실제 기동과 같은 변환기를 쓴다. */
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withBean(ContributionMarginReportExecutionGate.class)
        .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()));

    @Test
    @DisplayName("설정이 없으면 닫혀 있다")
    void isClosedByDefault() {
        runner.run(context -> assertThat(context.getBean(ContributionMarginReportExecutionGate.class).enabled()).isFalse());
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", "on", "yes", "1"})
    void opensForTrueValues(String value) {
        with(value).run(context -> assertThat(context.getBean(ContributionMarginReportExecutionGate.class).enabled()).isTrue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "off", "no", "0"})
    void staysClosedForFalseValues(String value) {
        with(value).run(context -> assertThat(context.getBean(ContributionMarginReportExecutionGate.class).enabled()).isFalse());
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "ture", "enabled"})
    @DisplayName("빈 값과 오타는 닫힘으로 넘기지 않고 기동을 멈춘다")
    void stopsStartupForUnreadableValues(String value) {
        with(value).run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner with(String value) {
        return runner.withPropertyValues("operations.contribution-margin.report.execution-enabled=" + value);
    }
}
