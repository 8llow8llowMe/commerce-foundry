package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.ConversationAiFailureClientAdapter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.ConversationAiUsageClientAdapter;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient.Window;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Batch;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Day;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Group;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Query;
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
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ConversationMetricsAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationMetricsAdminFacade.class, ConversationDailyMetricsProcessor.class, ConversationMetricsAdminPresenter.class,
    ConversationAiUsageProcessor.class, ConversationAiUsageClientAdapter.class, ConversationAiResponseProcessor.class,
    ConversationAiFailureClientAdapter.class, ConversationRecontactProcessor.class, ConversationRecontactObservationProcessor.class,
    ConversationAutomaticResolutionProcessor.class, ConversationAutomaticResolutionObservationProcessor.class,
    ConversationMetricsAdminControllerTest.Config.class})
@EnableConfigurationProperties({SupportRecontactMetricsProperties.class, SupportAutomaticResolutionMetricsProperties.class})
class ConversationMetricsAdminControllerTest {
    private static final String PATH = "/api/v1/admin/support/metrics";
    private static final LocalDate FROM = LocalDate.parse("2026-11-28");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    private static final Instant EARLIER_CUTOFF = Instant.parse("2026-11-30T15:00:00.123456Z");
    private static final Instant LATER_CUTOFF = Instant.parse("2026-12-02T00:00:00Z");
    /** 서울 2026-12-01 12:00:00.1234567 — 11-28~11-30 은 끝난 날, 12-01 부터는 열린 날이다. 나노초는 컷오프에서 절사된다. */
    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00.123456789Z");
    private static final Instant FAILURE_AS_OF = Instant.parse("2026-12-01T03:00:00.123456Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-01");

    @Autowired MockMvcTester mvc;
    @Autowired CircuitBreakerRegistry circuits;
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
    void distinguishesMissingSnapshotsZeroReceiptsAndZeroHandoffs() {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM.plusDays(3), LATER_CUTOFF, new ConversationMetricsCounts(2, 0, 0, 0, 0)),
            new ConversationDailyMetrics(FROM.plusDays(2), LATER_CUTOFF, new ConversationMetricsCounts(0, 0, 0, 0, 0)),
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 4, 1, 3))
        ));

        var days = List.of(new Day(FROM, EARLIER_CUTOFF), new Day(FROM.plusDays(2), LATER_CUTOFF), new Day(FROM.plusDays(3), LATER_CUTOFF));
        given(ledger.read(new Query(days))).willReturn(Response.success(new Batch("Asia/Seoul", days, List.of(
            new Group(FROM, "support-faq", null, "synthetic-model", "USD", null, 0L, null, null, null),
            new Group(FROM.plusDays(3), "support-faq", "openai", "requested", "USD", null, null, null, null, 12L)))));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("from", "to", "zone", "days")
            .containsEntry("from", FROM.toString()).containsEntry("to", TO.toString()).containsEntry("zone", "Asia/Seoul");
        body.extractingPath("$.dataBody.days[*].metricDate").asArray().containsExactly("2026-11-28", "2026-11-29", "2026-11-30", "2026-12-01");
        body.extractingPath("$.dataBody.days[0]").asMap().containsEntry("asOf", EARLIER_CUTOFF.toString())
            .containsEntry("receivedCount", 3).containsEntry("handoffRequestedCount", 2).containsEntry("handoffRate", 0.6667)
            .containsEntry("terminalCount", 5).containsEntry("resolvedCount", 4).containsEntry("closedCount", 1)
            .containsEntry("unconfirmedAiClosureCandidateCount", 3).containsEntry("unconfirmedClosureCount", null)
            .containsEntry("abandonedCount", null).containsEntry("automaticResolutionRate", null).containsEntry("recontactRate", null);
        body.extractingPath("$.dataBody.days[1]").asMap().containsOnlyKeys("metricDate", "asOf", "receivedCount", "handoffRequestedCount",
            "handoffRate", "terminalCount", "resolvedCount", "closedCount", "unconfirmedAiClosureCandidateCount",
            "unconfirmedClosureCount", "abandonedCount", "automaticResolutionRate", "recontactRate", "aiUsage", "aiResponse", "recontact",
            "automaticResolution")
            .allSatisfy((key, value) -> {
                if (!key.equals("metricDate") && !key.equals("aiUsage") && !key.equals("aiResponse") && !key.equals("recontact")
                    && !key.equals("automaticResolution")) {
                    assertThat(value).as(key).isNull();
                }
            });
        body.extractingPath("$.dataBody.days[2]").asMap().containsEntry("asOf", LATER_CUTOFF.toString())
            .containsEntry("receivedCount", 0).containsEntry("handoffRequestedCount", 0).containsEntry("handoffRate", null);
        body.extractingPath("$.dataBody.days[3].handoffRate").asNumber().isEqualTo(0.0);
        body.extractingPath("$.dataBody.days[*].aiUsage.status").asArray().containsExactly("OBSERVED", "NOT_AGGREGATED", "UNOBSERVED", "OBSERVED");
        body.extractingPath("$.dataBody.days[0].aiUsage.groups[0]").asMap()
            .containsEntry("feature", "support-faq").containsEntry("model", "synthetic-model")
            .containsEntry("provider", null).containsEntry("settledCostMicros", 0).containsEntry("measuredTokens", null);
        body.extractingPath("$.dataBody.days[1].aiUsage.groups").isNull();
        body.extractingPath("$.dataBody.days[2].aiUsage.groups").asArray().isEmpty();
        body.extractingPath("$.dataBody.days[3].aiUsage.groups[0]").asMap()
            .containsEntry("pendingEstimateMicros", 12).containsEntry("settledCostMicros", null);
        verify(ledger).read(new Query(days));
        verify(store).findByDateRange(FROM, TO);
        verifyNoInteractions(sourceMetrics);
    }

    @Test
    void theRecontactObservationIsDisabledByDefaultAndKeepsTheRateNull() {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 4, 1, 3),
                new ConversationAiUsage.Observation(EARLIER_CUTOFF, List.of()))));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk();
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].recontactRate").asArray().containsExactly(null, null, null, null);
        body.extractingPath("$.dataBody.days[*].automaticResolutionRate").asArray().containsExactly(null, null, null, null);
        body.extractingPath("$.dataBody.days[*].recontact.status").asArray().containsExactly("DISABLED", "DISABLED", "DISABLED", "DISABLED");
        body.extractingPath("$.dataBody.days[0].recontact").asMap()
            .containsOnlyKeys("status", "observationDays", "eligibleTerminalCount", "recontactedCount", "excludedGuestTerminalCount", "rate")
            .allSatisfy((key, value) -> {
                if (!key.equals("status")) {
                    assertThat(value).as(key).isNull();
                }
            });
        // 자동 해결 관측도 근거 시작일이 없어 꺼져 있고 저장소를 읽지 않는다 (#1783)
        body.extractingPath("$.dataBody.days[*].automaticResolution.status").asArray().containsExactly("DISABLED", "DISABLED", "DISABLED", "DISABLED");
        body.extractingPath("$.dataBody.days[0].automaticResolution").asMap()
            .containsOnlyKeys("status", "observationDays", "maturedTerminalCount", "confirmedResolutionCount", "rate")
            .allSatisfy((key, value) -> {
                if (!key.equals("status")) {
                    assertThat(value).as(key).isNull();
                }
            });
        verifyNoInteractions(sourceMetrics, metricsPort, guestSessions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void replaysCapturedDaysEvenIfTheUncapturedDayCannotReadTheLedger(boolean ledgerAvailable) {
        var storedAt = Instant.parse("2026-12-04T09:00:00.123456Z");
        var counts = new ConversationMetricsCounts(0, 0, 0, 0, 0);
        var group = new ConversationAiUsage.Group("support-faq", null, "stored-model", "USD", null, 0L, null, null, null);
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, counts, new ConversationAiUsage.Observation(storedAt, List.of(group))),
            new ConversationDailyMetrics(FROM.plusDays(1), EARLIER_CUTOFF, counts, new ConversationAiUsage.Observation(storedAt, List.of())),
            new ConversationDailyMetrics(FROM.plusDays(2), LATER_CUTOFF, counts)
        ));
        var legacy = new Day(FROM.plusDays(2), LATER_CUTOFF);
        var query = new Query(List.of(legacy));
        if (ledgerAvailable) {
            given(ledger.read(query)).willReturn(Response.success(new Batch("Asia/Seoul", List.of(legacy), List.of())));
        } else {
            given(ledger.read(query)).willThrow(mock(FeignException.class));
        }

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk();
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[0].aiUsage").asMap()
            .containsEntry("status", "OBSERVED").containsEntry("capturedAt", storedAt.toString());
        body.extractingPath("$.dataBody.days[0].aiUsage.groups[0]").asMap()
            .containsEntry("settledCostMicros", 0).containsEntry("provider", null);
        body.extractingPath("$.dataBody.days[1].aiUsage").asMap()
            .containsEntry("status", "UNOBSERVED").containsEntry("capturedAt", storedAt.toString());
        body.extractingPath("$.dataBody.days[2].aiUsage").asMap()
            .containsEntry("status", ledgerAvailable ? "UNOBSERVED" : "UNAVAILABLE").containsEntry("capturedAt", null);
        body.extractingPath("$.dataBody.days[3].aiUsage").asMap()
            .containsEntry("status", "NOT_AGGREGATED").containsEntry("capturedAt", null);
        verify(ledger).read(query);
        verifyNoMoreInteractions(ledger);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    void permitsExistingCsReadersAndAcceptsExactly31Days(MemberRole role) {
        LocalDate to = FROM.plusDays(31);
        var result = get(bearer(role), FROM.toString(), to.toString(), "DAY");
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.days").asArray().hasSize(31);
        verify(store).findByDateRange(FROM, to);
        verifyNoInteractions(ledger);
    }

    @Test
    void deniesAnonymousCustomerAndServiceTokenRequests() {
        SecurityEnvelopeAssertions.assertEnvelope(get(null, FROM.toString(), TO.toString(), "DAY").getResponse(),
            SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(get(bearer(MemberRole.CUSTOMER), FROM.toString(), TO.toString(), "DAY").getResponse(),
            SecurityErrorCode.FORBIDDEN);
        assertThat(get(TestServiceTokens.bearer("operations-service", "support-service"), FROM.toString(), TO.toString(), "DAY"))
            .hasStatus(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-28,2026-11-28",
        "2026-11-28,2026-11-27",
        "2026-11-28,2026-12-30",
        "0000-12-31,0001-01-01",
        "9999-12-31,+10000-01-01"
    })
    void rejectsInvalidRangesBeforeReading(String from, String to) {
        assertError(get(bearer(MemberRole.STAFF), from, to, "DAY"), HttpStatus.BAD_REQUEST, "SUPPORT_124");
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @CsvSource({
        ",2026-12-02,DAY,SUPPORT_199,from",
        "2026-11-28,,DAY,SUPPORT_199,to",
        "2026-11-28,2026-12-02,,SUPPORT_199,groupBy",
        "2026-11-28,2026-12-02,'',SUPPORT_199,groupBy",
        "2026-11-28T00:00:00Z,2026-12-02,DAY,SUPPORT_198,from",
        "2026-11-28+09:00,2026-12-02,DAY,SUPPORT_198,from",
        "2026-11-28,2026-02-30,DAY,SUPPORT_198,to",
        "2026-11-28,2026-12-02,MONTH,SUPPORT_198,groupBy"
    })
    void reportsInvalidParametersByField(String from, String to, String groupBy, String code, String field) {
        var result = get(bearer(MemberRole.STAFF), from, to, groupBy);
        assertError(result, HttpStatus.BAD_REQUEST, code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zone", "cutoff", "missing-day", "duplicate-group", "no-amount", "http", "token"})
    void keepsStoredMetricsWhenCostObservationIsUnavailable(String failure) {
        var day = new Day(FROM, EARLIER_CUTOFF);
        var query = new Query(List.of(day));
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 0, 0, 0))));
        var group = new Group(FROM, "support-faq", null, "model", "USD", null, 0L, null, null, null);
        switch (failure) {
            case "zone" -> given(ledger.read(query)).willReturn(Response.success(new Batch("UTC", List.of(day), List.of())));
            case "cutoff" -> given(ledger.read(query)).willReturn(
                Response.success(new Batch("Asia/Seoul", List.of(new Day(FROM, LATER_CUTOFF)), List.of())));
            case "missing-day" -> given(ledger.read(query)).willReturn(Response.success(new Batch("Asia/Seoul", List.of(), List.of())));
            case "duplicate-group" -> given(ledger.read(query)).willReturn(
                Response.success(new Batch("Asia/Seoul", List.of(day), List.of(group, group))));
            case "no-amount" -> given(ledger.read(query)).willReturn(Response.success(new Batch("Asia/Seoul", List.of(day), List.of(
                new Group(FROM, "support-faq", null, "model", "USD", null, null, null, null, null)))));
            case "http" -> given(ledger.read(query)).willThrow(mock(FeignException.class));
            case "token" -> given(ledger.read(query)).willThrow(new IllegalStateException("synthetic token issuer error"));
            default -> throw new AssertionError(failure);
        }

        var circuit = circuits.circuitBreaker("operations-ai-usage-read");
        int previousFailures = circuit.getMetrics().getNumberOfFailedCalls();
        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(circuit.getMetrics().getNumberOfFailedCalls()).isEqualTo(previousFailures + 1);
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[0].receivedCount").asNumber().isEqualTo(3);
        body.extractingPath("$.dataBody.days[0].aiUsage").asMap().containsEntry("status", "UNAVAILABLE").containsEntry("groups", null);
        body.extractingPath("$.dataBody.days[1].aiUsage.status").isEqualTo("NOT_AGGREGATED");
    }

    @Test
    void translatesStorageFailureToUnavailable() {
        given(store.findByDateRange(FROM, TO)).willThrow(new DataAccessResourceFailureException("test database detail"));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertError(result, HttpStatus.SERVICE_UNAVAILABLE, "SUPPORT_504");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage")
            .isEqualTo("상담 지표를 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }

    @Test
    void readsTheAiFailureRateOfEndedDaysOnceRegardlessOfSnapshots() {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 0, 0, 0),
                new ConversationAiUsage.Observation(EARLIER_CUTOFF, List.of()))));
        given(failures.read(FROM, TODAY, FAILURE_AS_OF)).willReturn(Response.success(window(FROM, TODAY, FAILURE_AS_OF, List.of(
            new SupportAiFailureMetricsClient.Day(FROM, 3L, 1L, 0L, 0L, 2L, 1L, 0L),
            new SupportAiFailureMetricsClient.Day(FROM.plusDays(1), 0L, 0L, 0L, 0L, 0L, 2L, 1L),
            new SupportAiFailureMetricsClient.Day(FROM.plusDays(2), 2L, 1L, 1L, 2L, 0L, 0L, 0L)))));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].aiResponse.status").asArray()
            .containsExactly("OBSERVED", "NO_ELIGIBLE_CALLS", "OBSERVED", "DAY_OPEN");
        body.extractingPath("$.dataBody.days[0].aiResponse").asMap().containsOnlyKeys("status", "failureCount", "eligibleCallCount",
                "failureRate", "pendingCount", "notSentCount", "abandonedCount", "provisional", "observedAt")
            .containsEntry("failureCount", 1).containsEntry("eligibleCallCount", 4).containsEntry("failureRate", 0.25)
            .containsEntry("pendingCount", 2).containsEntry("notSentCount", 1).containsEntry("abandonedCount", 0)
            .containsEntry("provisional", true).containsEntry("observedAt", FAILURE_AS_OF.toString());
        body.extractingPath("$.dataBody.days[1]").asMap().containsEntry("asOf", null).containsEntry("receivedCount", null);
        body.extractingPath("$.dataBody.days[1].aiResponse").asMap()
            .containsEntry("failureCount", 0).containsEntry("eligibleCallCount", 0).containsEntry("failureRate", null)
            .containsEntry("notSentCount", 2).containsEntry("abandonedCount", 1).containsEntry("provisional", false)
            .containsEntry("observedAt", FAILURE_AS_OF.toString());
        body.extractingPath("$.dataBody.days[2].aiResponse").asMap()
            .containsEntry("failureCount", 4).containsEntry("eligibleCallCount", 6).containsEntry("failureRate", 0.6667)
            .containsEntry("provisional", false);
        body.extractingPath("$.dataBody.days[3].aiResponse").asMap().containsEntry("status", "DAY_OPEN")
            .allSatisfy((key, value) -> {
                if (!key.equals("status")) {
                    assertThat(value).as(key).isNull();
                }
            });
        body.extractingPath("$.dataBody.days[0].receivedCount").asNumber().isEqualTo(3);
        body.extractingPath("$.dataBody.days[*].aiUsage.status").asArray()
            .containsExactly("UNOBSERVED", "NOT_AGGREGATED", "NOT_AGGREGATED", "NOT_AGGREGATED");
        verify(failures).read(FROM, TODAY, FAILURE_AS_OF);
        verifyNoMoreInteractions(failures);
        verifyNoInteractions(ledger);
    }

    @Test
    void reportsAZeroFailureRateOnlyWhenThereWereEligibleCalls() {
        var to = FROM.plusDays(1);
        given(failures.read(FROM, to, FAILURE_AS_OF)).willReturn(Response.success(window(FROM, to, FAILURE_AS_OF, List.of(
            new SupportAiFailureMetricsClient.Day(FROM, 5L, 0L, 0L, 0L, 0L, 0L, 0L)))));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), to.toString(), "DAY");

        assertThat(result).bodyJson().extractingPath("$.dataBody.days[0].aiResponse").asMap().containsEntry("status", "OBSERVED")
            .containsEntry("failureCount", 0).containsEntry("eligibleCallCount", 5).containsEntry("provisional", false);
        assertThat(result).bodyJson().extractingPath("$.dataBody.days[0].aiResponse.failureRate").asNumber().isEqualTo(0.0);
    }

    @Test
    void doesNotReadTheLedgerWhenNoRequestedDayHasEnded() {
        var result = get(bearer(MemberRole.STAFF), TODAY.toString(), TODAY.plusDays(2).toString(), "DAY");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.days[*].aiResponse.status").asArray().containsExactly("DAY_OPEN", "DAY_OPEN");
        verifyNoInteractions(failures);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zone", "from", "to", "cutoff", "missing-day", "unordered", "extra-day", "negative", "null-count", "overflow",
        "envelope", "no-body", "http", "token"})
    void marksEndedDaysUnavailableWithoutTouchingTheOtherColumns(String failure) {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 0, 0, 0),
                new ConversationAiUsage.Observation(EARLIER_CUTOFF, List.of()))));
        var days = new ArrayList<>(List.of(day(FROM, 1L), day(FROM.plusDays(1), 1L), day(FROM.plusDays(2), 1L)));
        Response<Window> response = switch (failure) {
            case "zone" -> Response.success(new Window(FROM, TODAY, "UTC", FAILURE_AS_OF, days));
            case "from" -> Response.success(window(FROM.minusDays(1), TODAY, FAILURE_AS_OF, days));
            case "to" -> Response.success(window(FROM, TODAY.plusDays(1), FAILURE_AS_OF, days));
            case "cutoff" -> Response.success(window(FROM, TODAY, NOW, days));
            case "missing-day" -> Response.success(window(FROM, TODAY, FAILURE_AS_OF, days.subList(0, 2)));
            case "unordered" -> Response.success(window(FROM, TODAY, FAILURE_AS_OF, List.of(days.get(1), days.get(0), days.get(2))));
            case "extra-day" -> {
                days.add(day(TODAY, 1L));
                yield Response.success(window(FROM, TODAY, FAILURE_AS_OF, days));
            }
            case "negative" -> {
                days.set(1, day(FROM.plusDays(1), -1L));
                yield Response.success(window(FROM, TODAY, FAILURE_AS_OF, days));
            }
            case "null-count" -> {
                days.set(1, day(FROM.plusDays(1), null));
                yield Response.success(window(FROM, TODAY, FAILURE_AS_OF, days));
            }
            case "overflow" -> {
                days.set(2, new SupportAiFailureMetricsClient.Day(FROM.plusDays(2), Long.MAX_VALUE, 1L, 0L, 0L, 0L, 0L, 0L));
                yield Response.success(window(FROM, TODAY, FAILURE_AS_OF, days));
            }
            case "envelope" -> Response.fail("AI_USAGE_501", "synthetic");
            case "no-body" -> Response.success(null);
            case "http", "token" -> null;
            default -> throw new AssertionError(failure);
        };
        if (failure.equals("http")) {
            given(failures.read(FROM, TODAY, FAILURE_AS_OF)).willThrow(mock(FeignException.class));
        } else if (failure.equals("token")) {
            given(failures.read(FROM, TODAY, FAILURE_AS_OF)).willThrow(new IllegalStateException("synthetic token issuer error"));
        } else {
            given(failures.read(FROM, TODAY, FAILURE_AS_OF)).willReturn(response);
        }

        var failureCircuit = circuits.circuitBreaker("operations-ai-failure-read");
        var costCircuit = circuits.circuitBreaker("operations-ai-usage-read");
        int previousFailures = failureCircuit.getMetrics().getNumberOfFailedCalls();
        int previousCostCalls = costCircuit.getMetrics().getNumberOfBufferedCalls();
        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(failureCircuit.getMetrics().getNumberOfFailedCalls()).isEqualTo(previousFailures + 1);
        assertThat(costCircuit.getMetrics().getNumberOfBufferedCalls()).isEqualTo(previousCostCalls);
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody.days[*].aiResponse.status").asArray()
            .containsExactly("UNAVAILABLE", "UNAVAILABLE", "UNAVAILABLE", "DAY_OPEN");
        body.extractingPath("$.dataBody.days[0].aiResponse").asMap().allSatisfy((key, value) -> {
            if (!key.equals("status")) {
                assertThat(value).as(key).isNull();
            }
        });
        body.extractingPath("$.dataBody.days[0].receivedCount").asNumber().isEqualTo(3);
        body.extractingPath("$.dataBody.days[0].handoffRate").asNumber().isEqualTo(0.6667);
        body.extractingPath("$.dataBody.days[0].aiUsage.status").isEqualTo("UNOBSERVED");
    }

    private static SupportAiFailureMetricsClient.Day day(LocalDate date, Long completed) {
        return new SupportAiFailureMetricsClient.Day(date, completed, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    private static Window window(LocalDate from, LocalDate to, Instant asOf, List<SupportAiFailureMetricsClient.Day> days) {
        return new Window(from, to, "Asia/Seoul", asOf, days);
    }

    private static void assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private MvcTestResult get(String authorization, String from, String to, String groupBy) {
        var request = mvc.get().uri(PATH);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        if (groupBy != null) {
            request.param("groupBy", groupBy);
        }
        return request.exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
