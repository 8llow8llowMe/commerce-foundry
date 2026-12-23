package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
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
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/** 재문의 관측을 켰을 때의 날짜 행 계약 (#472). 꺼진 기본값은 {@link ConversationMetricsAdminControllerTest} 가 본다. */
@WebMvcTest(ConversationMetricsAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationMetricsAdminFacade.class, ConversationDailyMetricsProcessor.class, ConversationMetricsAdminPresenter.class,
    ConversationAiUsageProcessor.class, ConversationAiUsageClientAdapter.class, ConversationAiResponseProcessor.class,
    ConversationAiFailureClientAdapter.class, ConversationRecontactProcessor.class, ConversationRecontactObservationProcessor.class,
    ConversationAutomaticResolutionProcessor.class, ConversationAutomaticResolutionObservationProcessor.class,
    ConversationMetricsAdminRecontactControllerTest.Config.class})
@EnableConfigurationProperties({SupportRecontactMetricsProperties.class, SupportAutomaticResolutionMetricsProperties.class})
@TestPropertySource(properties = {"support.metrics.recontact.enabled=true", "support.metrics.recontact.observation-days=1"})
class ConversationMetricsAdminRecontactControllerTest {
    private static final String PATH = "/api/v1/admin/support/metrics";
    private static final LocalDate FROM = LocalDate.parse("2026-11-28");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    /** 서울 2026-12-01 12:00 — N = 1 이면 11-28 · 11-29 는 관측이 끝났고 11-30(어제) · 12-01(오늘)은 관측 중이다. 나노초는 컷오프에서 절사된다. */
    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00.123456789Z");
    private static final Instant AS_OF = Instant.parse("2026-12-01T03:00:00.123456Z");
    private static final Instant FIRST_DAY_START = Instant.parse("2026-11-27T15:00:00Z");
    private static final Instant SECOND_DAY_START = Instant.parse("2026-11-28T15:00:00Z");
    private static final Instant THIRD_DAY_START = Instant.parse("2026-11-29T15:00:00Z");
    private static final long WINDOW_SECONDS = Duration.ofDays(1).toSeconds();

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
    void reportsEachStatusIndependentlyOfTheStoredSnapshots() {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM.plusDays(1), AS_OF, new ConversationMetricsCounts(2, 1, 0, 0, 0))));
        given(sourceMetrics.findRecontactCandidates(FIRST_DAY_START, SECOND_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)), WINDOW_SECONDS, 0, 500))
            .willReturn(List.of(
                new RecontactCandidate(1, null, FIRST_DAY_START.plusSeconds(60), true),
                new RecontactCandidate(2, null, FIRST_DAY_START.plusSeconds(70), false),
                new RecontactCandidate(3, 33L, FIRST_DAY_START.plusSeconds(80), false),
                new RecontactCandidate(4, 44L, FIRST_DAY_START.plusSeconds(90), true)));
        given(sourceMetrics.findRecontactCandidates(SECOND_DAY_START, THIRD_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)), WINDOW_SECONDS, 0, 500))
            .willReturn(List.of());
        // 33 은 창 전체를 관측했고, 44 는 창이 끝나기 전에 만료돼 분모에서 빠진다.
        given(guestSessions.observationUntil(Set.of(33L, 44L))).willReturn(Map.of(
            33L, FIRST_DAY_START.plusSeconds(80).plus(Duration.ofDays(1)),
            44L, FIRST_DAY_START.plusSeconds(90).plus(Duration.ofDays(1)).minusSeconds(1)));

        var result = get(FROM, TO);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].recontact.status").asArray()
            .containsExactly("OBSERVED", "NO_ELIGIBLE_TERMINALS", "OBSERVING", "OBSERVING");
        body.extractingPath("$.dataBody.days[0].recontact").asMap()
            .containsOnlyKeys("status", "observationDays", "eligibleTerminalCount", "recontactedCount", "excludedGuestTerminalCount", "rate")
            .containsEntry("observationDays", 1).containsEntry("eligibleTerminalCount", 3).containsEntry("recontactedCount", 1)
            .containsEntry("excludedGuestTerminalCount", 1).containsEntry("rate", 0.3333);
        body.extractingPath("$.dataBody.days[0]").asMap()
            .containsEntry("asOf", null).containsEntry("receivedCount", null).containsEntry("recontactRate", 0.3333)
            .containsEntry("automaticResolutionRate", null);
        body.extractingPath("$.dataBody.days[1].recontact").asMap()
            .containsEntry("observationDays", 1).containsEntry("eligibleTerminalCount", 0).containsEntry("recontactedCount", 0)
            .containsEntry("excludedGuestTerminalCount", 0).containsEntry("rate", null);
        body.extractingPath("$.dataBody.days[1]").asMap()
            .containsEntry("receivedCount", 2).containsEntry("recontactRate", null);
        body.extractingPath("$.dataBody.days[2].recontact").asMap()
            .containsEntry("observationDays", 1).containsEntry("eligibleTerminalCount", null).containsEntry("recontactedCount", null)
            .containsEntry("excludedGuestTerminalCount", null).containsEntry("rate", null);
        body.extractingPath("$.dataBody.days[*].recontactRate").asArray().containsExactly(0.3333, null, null, null);
        verify(sourceMetrics).findRecontactCandidates(FIRST_DAY_START, SECOND_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)), WINDOW_SECONDS, 0, 500);
        verify(sourceMetrics).findRecontactCandidates(SECOND_DAY_START, THIRD_DAY_START, AS_OF, AS_OF.minus(Duration.ofDays(1)), WINDOW_SECONDS, 0, 500);
        verifyNoMoreInteractions(sourceMetrics);
        verify(guestSessions).observationUntil(Set.of(33L, 44L));
        verifyNoMoreInteractions(guestSessions);
    }

    @Test
    void anObservationOfOnlyOngoingDaysReadsNothing() {
        var result = get(LocalDate.parse("2026-11-30"), LocalDate.parse("2026-12-03"));

        assertThat(result).hasStatusOk();
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].recontact.status").asArray().containsExactly("OBSERVING", "OBSERVING", "OBSERVING");
        body.extractingPath("$.dataBody.days[*].recontact.observationDays").asArray().containsExactly(1, 1, 1);
        verifyNoInteractions(sourceMetrics, guestSessions);
    }

    @Test
    void aRecontactStorageFailureIsTheSameUnavailableErrorAsTheSnapshotRead() {
        given(sourceMetrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), anyLong(), anyInt()))
            .willThrow(new DataAccessResourceFailureException("test database detail"));

        var result = get(FROM, TO);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SUPPORT_504");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage")
            .isEqualTo("상담 지표를 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.");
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
