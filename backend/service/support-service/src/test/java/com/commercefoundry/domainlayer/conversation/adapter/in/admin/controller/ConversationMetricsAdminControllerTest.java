package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationDailyMetricsStorePort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ConversationMetricsAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationMetricsAdminFacade.class, ConversationDailyMetricsProcessor.class, ConversationMetricsAdminPresenter.class})
class ConversationMetricsAdminControllerTest {
    private static final String PATH = "/api/v1/admin/support/metrics";
    private static final LocalDate FROM = LocalDate.parse("2026-11-28");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    private static final Instant EARLIER_CUTOFF = Instant.parse("2026-11-30T15:00:00.123456Z");
    private static final Instant LATER_CUTOFF = Instant.parse("2026-12-02T00:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationDailyMetricsStorePort store;
    @MockitoBean ConversationMetricsProcessor sourceMetrics;

    @Test
    void distinguishesMissingSnapshotsZeroReceiptsAndZeroHandoffs() {
        given(store.findByDateRange(FROM, TO)).willReturn(List.of(
            new ConversationDailyMetrics(FROM.plusDays(3), LATER_CUTOFF, new ConversationMetricsCounts(2, 0, 0, 0, 0)),
            new ConversationDailyMetrics(FROM.plusDays(2), LATER_CUTOFF, new ConversationMetricsCounts(0, 0, 0, 0, 0)),
            new ConversationDailyMetrics(FROM, EARLIER_CUTOFF, new ConversationMetricsCounts(3, 2, 4, 1, 3))
        ));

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
            "unconfirmedClosureCount", "abandonedCount", "automaticResolutionRate", "recontactRate")
            .allSatisfy((key, value) -> {
                if (!key.equals("metricDate")) {
                    assertThat(value).as(key).isNull();
                }
            });
        body.extractingPath("$.dataBody.days[2]").asMap().containsEntry("asOf", LATER_CUTOFF.toString())
            .containsEntry("receivedCount", 0).containsEntry("handoffRequestedCount", 0).containsEntry("handoffRate", null);
        body.extractingPath("$.dataBody.days[3].handoffRate").asNumber().isEqualTo(0.0);
        verify(store).findByDateRange(FROM, TO);
        verifyNoInteractions(sourceMetrics);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    void permitsExistingCsReadersAndAcceptsExactly31Days(MemberRole role) {
        LocalDate to = FROM.plusDays(31);
        var result = get(bearer(role), FROM.toString(), to.toString(), "DAY");
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.days").asArray().hasSize(31);
        verify(store).findByDateRange(FROM, to);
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

    @Test
    void translatesStorageFailureToUnavailable() {
        given(store.findByDateRange(FROM, TO)).willThrow(new DataAccessResourceFailureException("test database detail"));

        var result = get(bearer(MemberRole.STAFF), FROM.toString(), TO.toString(), "DAY");

        assertError(result, HttpStatus.SERVICE_UNAVAILABLE, "SUPPORT_504");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage")
            .isEqualTo("상담 지표를 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.");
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
