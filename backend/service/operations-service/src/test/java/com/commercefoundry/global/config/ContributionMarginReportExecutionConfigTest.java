package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.application.service.ContributionMarginReportExecutionFacade;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortObservationProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginOrderCohortProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportJobProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportReadProcessor;
import com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;

class ContributionMarginReportExecutionConfigTest {

    private static final Query QUERY = new Query(Instant.parse("2026-05-01T00:00:00Z"), Instant.parse("2026-06-01T00:00:00Z"), CurrencyCode.KRW);
    private static final ContributionMarginReportAttempt ATTEMPT = new ContributionMarginReportAttempt(36_220L, "synthetic-worker", 1, "{}", () -> { });

    @ParameterizedTest
    @ValueSource(strings = {"operations.contribution-margin.report.execution-enabled=true",
        "operations.contribution-margin.report.execution-enabled=false", "synthetic.setting-missing=true"})
    @DisplayName("접수 설정과 무관하게 핸들러와 운영 포트를 등록한다")
    void registersTheHandlerRegardlessOfTheSetting(String property) {
        runner().withPropertyValues(property).run(context -> assertThat(context).hasNotFailed()
            .hasSingleBean(ContributionMarginReportJobProcessor.class).hasSingleBean(VerifiedContributionMarginCohortPort.class));
    }

    @Test
    @DisplayName("접수가 켜져 있을 때만 증거 테이블을 확인하고, 확인하지 못하면 기동하지 않는다")
    void checksTheSchemaAtStartupOnlyWhenOpen() throws SQLException {
        var unreachable = mock(DataSource.class);
        when(unreachable.getConnection()).thenThrow(new SQLException("synthetic", "08001"));
        var runner = runner(unreachable);

        runner.withPropertyValues("operations.contribution-margin.report.execution-enabled=true")
            .run(context -> assertThat(context).hasFailed().getFailure().isInstanceOf(IllegalStateException.class).hasMessageContaining("SQLState=08001"));
        runner.withPropertyValues("operations.contribution-margin.report.execution-enabled=false")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("다른 포트 빈이 있으면 운영 포트를 만들지 않는다")
    void yieldsToAnotherPort() {
        VerifiedContributionMarginCohortPort standIn = (attempt, query) -> null;
        runner().withBean(VerifiedContributionMarginCohortPort.class, () -> standIn).run(context -> {
            assertThat(context).hasSingleBean(ContributionMarginReportJobProcessor.class);
            assertThat(context.getBean(VerifiedContributionMarginCohortPort.class)).isSameAs(standIn);
        });
    }

    @Test
    @DisplayName("자동 설정 목록에 있어 서비스와 시험의 빈 정의 뒤에 평가된다")
    void isEvaluatedAsAnAutoConfiguration() {
        assertThat(ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()))
            .contains(ContributionMarginReportExecutionConfig.class.getName());
    }

    @Test
    @DisplayName("완결된 관측만 증거로 만들고, 결제 승인과 주문이 어긋나면 고정하지 않고 거절한다")
    void capturesOnlyACompleteObservation() {
        var order = ContributionMarginCohortFixtures.order(1, QUERY.from(), CurrencyCode.KRW, 1_000, 1);
        var facade = mock(ContributionMarginReportExecutionFacade.class);
        when(facade.load(eq(ATTEMPT), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());

        assertThat(port(facade, List.of(order), List.of(order)).load(ATTEMPT, QUERY).orders()).containsExactly(order);
        assertThat(port(facade, List.of(), List.of()).load(ATTEMPT, QUERY).orders()).isEmpty();
        assertRejected(port(facade, List.of(order), List.of()), QUERY);
        assertRejected(port(facade, List.of(), List.of(order)), QUERY);
    }

    @Test
    @DisplayName("고정한 증거가 요청과 다른 기간·통화의 것이면 쓰지 않는다")
    void verifiesThePinnedEvidenceAgainstTheRequest() {
        var pinned = ContributionMarginCohortEvidence.capture(ATTEMPT.jobId(), ATTEMPT.number(), QUERY, observations(List.of(), List.of()).observe(QUERY));
        var facade = mock(ContributionMarginReportExecutionFacade.class);
        when(facade.load(eq(ATTEMPT), any())).thenReturn(pinned);
        var port = port(facade, List.of(), List.of());

        assertThat(port.load(ATTEMPT, QUERY).orders()).isEmpty();
        assertRejected(port, new Query(QUERY.from(), QUERY.to(), CurrencyCode.USD));
        assertRejected(port, new Query(QUERY.from().plusSeconds(1), QUERY.to(), CurrencyCode.KRW));
    }

    private static void assertRejected(VerifiedContributionMarginCohortPort port, Query query) {
        assertThatThrownBy(() -> port.load(ATTEMPT, query)).isInstanceOfSatisfying(ContributionMarginSourceFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
    }

    private static VerifiedContributionMarginCohortPort port(ContributionMarginReportExecutionFacade facade, List<ContributionMarginOrderFacts> approved,
        List<ContributionMarginOrderFacts> paid) {
        return new ContributionMarginReportExecutionConfig().verifiedContributionMarginCohorts(facade, observations(approved, paid));
    }

    private static ContributionMarginCohortObservationProcessor observations(List<ContributionMarginOrderFacts> approved,
        List<ContributionMarginOrderFacts> paid) {
        return new ContributionMarginCohortObservationProcessor(query -> ContributionMarginCohortFixtures.references(approved),
            (query, expected) -> ContributionMarginCohortFixtures.observation(query, expected, paid));
    }

    /** 의존 빈은 대역이고 스키마 가드의 질의는 성공한다. */
    private static ApplicationContextRunner runner() {
        return runner(mock(DataSource.class, RETURNS_DEEP_STUBS));
    }

    private static ApplicationContextRunner runner(DataSource dataSource) {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ContributionMarginReportExecutionConfig.class))
            .withBean(ContributionMarginReportExecutionGate.class)
            .withBean(ContributionMarginReportExecutionFacade.class, () -> mock(ContributionMarginReportExecutionFacade.class))
            .withBean(ContributionMarginCohortObservationProcessor.class, () -> observations(List.of(), List.of()))
            .withBean(ContributionMarginOrderCohortProcessor.class, () -> mock(ContributionMarginOrderCohortProcessor.class))
            .withBean(ContributionMarginReportReadProcessor.class, () -> mock(ContributionMarginReportReadProcessor.class))
            .withBean(ObjectMapper.class, () -> mock(ObjectMapper.class))
            .withBean(DataSource.class, () -> dataSource);
    }
}
