package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.ConversationAiFailureClientAdapter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.ConversationAiUsageClientAdapter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationDailyMetricsStorePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiResponseProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 자동 해결 근거 시작일을 넣었을 때의 날짜 행 계약 (#1783). 꺼진 기본값은 {@link ConversationMetricsAdminControllerTest} 가 본다. */
@WebMvcTest(ConversationMetricsAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationMetricsAdminFacade.class, ConversationDailyMetricsProcessor.class, ConversationMetricsAdminPresenter.class,
    ConversationAiUsageProcessor.class, ConversationAiUsageClientAdapter.class, ConversationAiResponseProcessor.class,
    ConversationAiFailureClientAdapter.class, ConversationRecontactProcessor.class, ConversationRecontactObservationProcessor.class,
    ConversationAutomaticResolutionProcessor.class, ConversationAutomaticResolutionObservationProcessor.class,
    ConversationMetricsAdminAutomaticResolutionControllerTest.Config.class})
@EnableConfigurationProperties({SupportRecontactMetricsProperties.class, SupportAutomaticResolutionMetricsProperties.class})
@TestPropertySource(properties = {"support.metrics.automatic-resolution.evidence-from=2026-11-28", "support.metrics.recontact.observation-days=1"})
class ConversationMetricsAdminAutomaticResolutionControllerTest {
    private static final String PATH = "/api/v1/admin/support/metrics";
    private static final LocalDate FROM = LocalDate.parse("2026-11-28");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    /** 서울 2026-12-01 12:00 — N = 1 이면 11-28 · 11-29 는 관측이 끝났고 11-30(어제) · 12-01(오늘)은 관측 중이다. 나노초는 컷오프에서 절사된다. */
    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00.123456789Z");
    private static final Instant AS_OF = Instant.parse("2026-12-01T03:00:00.123456Z");
    private static final Instant FIRST_DAY_START = Instant.parse("2026-11-27T15:00:00Z");
    private static final Instant SECOND_DAY_START = Instant.parse("2026-11-28T15:00:00Z");
    private static final Instant THIRD_DAY_START = Instant.parse("2026-11-29T15:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationDailyMetricsStorePort store;
    @MockitoBean ConversationMetricsProcessor sourceMetrics;
    @MockitoBean ConversationMetricsReadPort metricsPort;
    @MockitoBean SupportAiUsageMetricsClient ledger;
    @MockitoBean SupportAiFailureMetricsClient failures;
    @MockitoBean GuestSessionProcessor guestSessions;

    @TestConfiguration
    static class Config {
        @Bean
        CircuitBreakerRegistry ledgerCircuits() {
            return CircuitBreakerRegistry.ofDefaults();
        }

        @Bean
        Clock metricsClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Test
    void reportsEachStatusAndKeepsTheRateNullOutsideObservedDays() {
        given(metricsPort.countAutomaticResolution(FIRST_DAY_START, SECOND_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1))))
            .willReturn(new ConversationAutomaticResolutionCounts(3, 1));
        given(metricsPort.countAutomaticResolution(SECOND_DAY_START, THIRD_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1))))
            .willReturn(new ConversationAutomaticResolutionCounts(0, 0));

        var result = get(FROM.minusDays(1), TO.minusDays(1));

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].automaticResolution.status").asArray()
            .containsExactly("BEFORE_EVIDENCE", "OBSERVED", "NO_ELIGIBLE_TERMINALS", "OBSERVING");
        body.extractingPath("$.dataBody.days[*].automaticResolutionRate").asArray().containsExactly(null, 0.3333, null, null);
        body.extractingPath("$.dataBody.days[0].automaticResolution").asMap()
            .containsEntry("observationDays", 1).containsEntry("maturedTerminalCount", null).containsEntry("confirmedResolutionCount", null)
            .containsEntry("rate", null);
        body.extractingPath("$.dataBody.days[1].automaticResolution").asMap()
            .containsOnlyKeys("status", "observationDays", "maturedTerminalCount", "confirmedResolutionCount", "rate")
            .containsEntry("observationDays", 1).containsEntry("maturedTerminalCount", 3).containsEntry("confirmedResolutionCount", 1)
            .containsEntry("rate", 0.3333);
        body.extractingPath("$.dataBody.days[2].automaticResolution").asMap()
            .containsEntry("maturedTerminalCount", 0).containsEntry("confirmedResolutionCount", 0).containsEntry("rate", null);
        body.extractingPath("$.dataBody.days[3].automaticResolution").asMap()
            .containsEntry("observationDays", 1).containsEntry("maturedTerminalCount", null).containsEntry("rate", null);
        // 재문의 관측이 꺼져 있어도 관측 창 N 은 같은 설정을 쓴다.
        body.extractingPath("$.dataBody.days[*].recontact.status").asArray().containsExactly("DISABLED", "DISABLED", "DISABLED", "DISABLED");
        verify(metricsPort).countAutomaticResolution(FIRST_DAY_START, SECOND_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)));
        verify(metricsPort).countAutomaticResolution(SECOND_DAY_START, THIRD_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)));
        verifyNoMoreInteractions(metricsPort);
        verifyNoInteractions(sourceMetrics, guestSessions);
    }

    @Test
    void aStorageFailureIsTheSameUnavailableErrorAsTheSnapshotRead() {
        given(metricsPort.countAutomaticResolution(any(), any(), any(), any())).willThrow(new DataAccessResourceFailureException("test database detail"));

        var result = get(FROM, TO);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SUPPORT_504");
        verifyNoInteractions(ledger, failures);
    }

    private MvcTestResult get(LocalDate from, LocalDate to) {
        return mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer()).param("from", from.toString()).param("to", to.toString())
            .param("groupBy", "DAY").exchange();
    }

    private static String bearer() {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();
    }
}
