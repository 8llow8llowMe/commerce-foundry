package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantFindingExplanationSubmitRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception.AssistantFindingExplanationExceptionHandler;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantFindingExplanationAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingExplanationFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationFactProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationStorageProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.support.AssistantFindingFixtures;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 탐지 결과 설명 접수 · 조회 API 의 HTTP 계약. 실제 Facade · Presenter · 예외 핸들러를 쓰고 작업 엔진과 감사만 대역이다. 접수 규칙과 상태 매핑은
 * {@code AssistantFindingExplanationFacadeTest} 가 본다. 값은 모두 가짜다.
 */
@WebMvcTest(AssistantFindingExplanationAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, AssistantFindingExplanationFacade.class,
    JobConcurrentRegistrationProcessor.class, AssistantFindingExplanationFactProcessor.class, AssistantFindingExplanationStorageProcessor.class,
    AssistantFindingQueryProcessor.class, AssistantFindingTypePolicy.class, AssistantFindingExplanationAdminPresenter.class,
    AssistantFindingExplanationExceptionHandler.class, AssistantFindingExplanationAdminControllerTest.Fixtures.class})
class AssistantFindingExplanationAdminControllerTest {

    private static final String PATH = "/api/v1/admin/assistant/finding-explanations";
    private static final String KEY = "11f0a000-0000-4000-8000-00000000000a";
    private static final String BODY = "{\"type\":\"OVERDUE_FULFILLMENT\"}";
    private static final long EXPLANATION_ID = 9007199254740993L;
    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private AssistantFindingExplanationStorageProcessor storage;

    @Autowired
    private AssistantFindingExplanationFactProcessor facts;

    @MockitoBean
    private JobRegistrationProcessor registration;

    @MockitoBean
    private JobContextReadProcessor jobs;

    @MockitoBean
    private OperationsAdminAuditProcessor audit;

    @MockitoBean
    private AssistantFindingExplanationJobProcessor handler;

    @MockitoBean
    private AssistantFindingQueryPort findings;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        AssistantFindingProperties assistantFindingProperties() {
            return AssistantFindingFixtures.enabled(EnumSet.allOf(AssistantFindingType.class));
        }

        @Bean
        AssistantFindingExplanationProperties assistantFindingExplanationProperties() {
            return new AssistantFindingExplanationProperties(true);
        }
    }

    @BeforeEach
    void modelIsPresent() {
        when(handler.modelAvailable()).thenReturn(true);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("접수하면 202 · Location · no-store 와 문자열 설명 아이디 · 종류를 준다")
    void acceptsAnExplanation(MemberRole role) throws Exception {
        when(registration.register(any())).thenAnswer(call -> {
            JobRequest request = call.getArgument(0);
            return new JobRegistration(Job.register(EXPLANATION_ID, request.type(), request.payloadJson(), request.dedupKey(),
                request.requestedByMemberId(), 0, NOW, 2), true);
        });

        var response = post(role, KEY, BODY);

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isEqualTo(PATH + "/" + EXPLANATION_ID);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode data = body(response).get("dataBody");
        assertThat(data.get("explanationId").asString()).isEqualTo(Long.toString(EXPLANATION_ID));
        assertThat(data.get("replayed").asBoolean()).isFalse();
        assertThat(data.at("/type/code").asString()).isEqualTo("OVERDUE_FULFILLMENT");
        assertThat(data.at("/type/name").asString()).isEqualTo("출고 지연 주문");
        assertThat(response.getContentAsString()).doesNotContain(KEY);
        verify(audit).assistantFindingExplanationRequested(TestTokens.MEMBER_ID, EXPLANATION_ID, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{", "[]", "\"OVERDUE_FULFILLMENT\"", "{}", "{\"type\":null}", "{\"type\":\"\"}", "{\"type\":\"overdue\"}", "{\"type\":0}", "{\"type\":true}",
        "{\"type\":[\"OVERDUE_FULFILLMENT\"]}"
    })
    @DisplayName("깨진 본문 · 문자열이 아닌 종류 · 종류 형식 오류는 400 ASSISTANT_FINDING_103 이고 예외 원문을 내지 않는다")
    void rejectsMalformedBodies(String body) throws Exception {
        assertError(post(MemberRole.MANAGER, KEY, body), 400, "ASSISTANT_FINDING_103");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("요청 키가 없으면 104, 본문이 없으면 103, 목록에 보이지 않는 종류는 이유와 상관없이 404 001 이다")
    void distinguishesInputErrors() throws Exception {
        assertError(post(MemberRole.MANAGER, null, BODY), 400, "ASSISTANT_FINDING_104");
        assertError(post(MemberRole.MANAGER, KEY, null), 400, "ASSISTANT_FINDING_103");
        var denied = post(MemberRole.MANAGER, KEY, "{\"type\":\"PAYMENT_FAILURE_SPIKE\"}");
        var unknown = post(MemberRole.MANAGER, KEY, "{\"type\":\"FUTURE_KIND\"}");
        assertError(denied, 404, "ASSISTANT_FINDING_001");
        assertThat(unknown.getContentAsString()).isEqualTo(denied.getContentAsString());
        verifyNoInteractions(registration);
    }

    @Test
    @DisplayName("같은 키의 진행 중 설명과 종류가 다르면 409 이고 아이디 · 저장된 종류를 내지 않는다")
    void rejectsAnotherTypeUnderTheSameKey() throws Exception {
        when(registration.register(any())).thenAnswer(call -> {
            JobRequest request = call.getArgument(0);
            return new JobRegistration(Job.register(EXPLANATION_ID, request.type(), storage.writeInput(AssistantFindingType.UNRESOLVED_RETURN), request.dedupKey(),
                request.requestedByMemberId(), 0, NOW, 2), false);
        });

        var response = post(MemberRole.MANAGER, KEY, BODY);

        assertError(response, 409, "ASSISTANT_FINDING_003");
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isNull();
        assertThat(response.getContentAsString()).doesNotContain(Long.toString(EXPLANATION_ID), "UNRESOLVED_RETURN");
    }

    @Test
    @DisplayName("모델이 없거나 처리기가 없으면 502, 접수 저장소 실패와 남은 충돌은 503, 조회 저장소 실패는 504 코드다")
    void distinguishesUnavailableStates() throws Exception {
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.UNKNOWN_JOB_TYPE, "ASSISTANT_FINDING_EXPLANATION"),
            new DataAccessResourceFailureException("synthetic-private-sql"), new CannotCreateTransactionException("synthetic-private-tx"),
            new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(any(), any())).thenReturn(Optional.empty());
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "ASSISTANT_FINDING_502");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "ASSISTANT_FINDING_503");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "ASSISTANT_FINDING_503");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "ASSISTANT_FINDING_503");

        when(jobs.findById(anyLong())).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"));
        assertError(get(MemberRole.MANAGER, Long.toString(EXPLANATION_ID)), 503, "ASSISTANT_FINDING_504");

        when(handler.modelAvailable()).thenReturn(false);
        assertError(post(MemberRole.MANAGER, null, null), 503, "ASSISTANT_FINDING_502");
    }

    @Test
    @DisplayName("설명은 스캔 상태 · 건수 · 심각도 셋 · 문장 · 안내로 나가고 작업 정보는 없다. 읽을 수 없는 결과는 explanation 이 null 이다")
    void returnsTheExplanation() throws Exception {
        var counts = new AssistantFindingOpenCounts(0, 11, 1);
        var type = AssistantFindingType.OVERDUE_FULFILLMENT;
        stored(storage.writeExplanation(facts.withSelection(type, NOW, AssistantFindingFixtures.completed(counts, NOW.minusSeconds(60)),
            facts.candidates(type, counts), List.of("NEXT"))));

        var response = get(MemberRole.MANAGER, Long.toString(EXPLANATION_ID));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode data = body(response).get("dataBody");
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("explanationId", "status", "type", "retryScheduledAt", "failureNotice", "explanation");
        assertThat(data.get("explanationId").asString()).isEqualTo(Long.toString(EXPLANATION_ID));
        assertThat(data.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(data.at("/type/code").asString()).isEqualTo("OVERDUE_FULFILLMENT");
        JsonNode explanation = data.get("explanation");
        assertThat(explanation.get("countedAt").asString()).isEqualTo("2026-12-30T01:00:00Z");
        assertThat(explanation.propertyNames()).containsExactlyInAnyOrder("countedAt", "scanState", "lastCompleteScanAt", "openCount", "severityCounts", "sentences", "notices");
        assertThat(explanation.get("scanState")).isEqualTo(JSON.readTree("""
            {"code":"COMPLETED","name":"끝까지 실행함","description":"마지막 탐지를 끝까지 실행했습니다."}"""));
        assertThat(explanation.get("lastCompleteScanAt").asString()).isEqualTo("2026-12-30T00:59:00Z");
        assertThat(explanation.get("openCount").asLong()).isEqualTo(12);
        assertThat(explanation.at("/severityCounts/0/severity/code").asString()).isEqualTo("CRITICAL");
        assertThat(explanation.at("/severityCounts/2/count").asLong()).isZero();
        assertThat(explanation.get("sentences")).isEqualTo(JSON.readTree("""
            [{"code":"COUNT","text":"확인이 필요한 ‘출고 지연 주문’ 탐지 결과는 12건입니다."},
             {"code":"RULE","text":"결제 후 48시간이 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다."},
             {"code":"NEXT","text":"탐지 결과 목록에서 주문을 하나씩 열어 출고가 늦어진 이유를 확인해 주세요."}]"""));
        assertThat(explanation.get("notices").size()).isEqualTo(2);
        assertThat(response.getContentAsString()).doesNotContain("assistant-finding-explanation", "ASSISTANT_FINDING_EXPLANATION", "worker");

        stored(storage.writeExplanation(facts.withoutSelection(type, NOW, AssistantFindingOpenSnapshot.of(new AssistantFindingOpenCounts(0, 0, 0), null))));
        JsonNode unknown = body(get(MemberRole.MANAGER, Long.toString(EXPLANATION_ID))).at("/dataBody/explanation");
        assertThat(unknown.at("/scanState/code").asString()).isEqualTo("NEVER_COMPLETED");
        assertThat(unknown.get("lastCompleteScanAt").isNull()).as("칸은 있고 값만 null").isTrue();
        assertThat(unknown.get("notices").size()).isEqualTo(3);

        stored("{\"v\":9}");
        JsonNode unreadable = body(get(MemberRole.MANAGER, Long.toString(EXPLANATION_ID))).get("dataBody");
        assertThat(unreadable.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(unreadable.get("explanation").isNull()).isTrue();
    }

    @Test
    @DisplayName("없는 설명은 404 002, 아이디 형식 오류는 400 105 다")
    void distinguishesReadErrors() throws Exception {
        when(jobs.findById(anyLong())).thenReturn(Optional.empty());

        assertError(get(MemberRole.MANAGER, "1"), 404, "ASSISTANT_FINDING_002");
        assertError(get(MemberRole.MANAGER, "abc"), 400, "ASSISTANT_FINDING_105");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"STAFF", "CUSTOMER"})
    @DisplayName("REPORT_READ 가 없으면 접수 · 조회 모두 403 이고(목록을 보는 STAFF 도 같다), 토큰이 없으면 401 이다")
    void requiresReportRead(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(post(role, null, BODY), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(get(role, "bad"), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH + "/1").exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(registration, jobs, audit);
    }

    @Test
    @DisplayName("접수는 새 감사 action 을 선언하고, 두 핸들러 모두 REPORT_READ 와 목록 권한을 함께 요구한다")
    void declaresAuditAndPermission() throws Exception {
        var submit = AssistantFindingExplanationAdminController.class
            .getMethod("submit", MemberPrincipal.class, String.class, AssistantFindingExplanationSubmitRequest.class);
        var get = AssistantFindingExplanationAdminController.class.getMethod("get", MemberPrincipal.class, String.class);

        assertThat(submit.getAnnotation(AdminAudited.class).action()).isEqualTo("ASSISTANT_FINDING_EXPLANATION_REQUEST");
        for (var method : List.of(submit, get)) {
            assertThat(method.getAnnotation(PreAuthorize.class).value()).isEqualTo(AdminAuthority.REPORT_READ + " and " + AssistantFindingAdminController.READ_AUTHORITY);
        }
    }

    private void stored(String resultJson) {
        var job = Job.register(EXPLANATION_ID, "ASSISTANT_FINDING_EXPLANATION", storage.writeInput(AssistantFindingType.OVERDUE_FULFILLMENT),
            "assistant-finding-explanation:key", TestTokens.MEMBER_ID, 0, NOW, 2).claim("worker", NOW, Duration.ofMinutes(1)).succeed(resultJson, NOW);
        when(jobs.findById(EXPLANATION_ID)).thenReturn(Optional.of(job));
    }

    private MockHttpServletResponse post(MemberRole role, String key, String body) {
        var request = mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(role));
        if (key != null) {
            request = request.header("Idempotency-Key", key);
        }
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange().getResponse();
    }

    private MockHttpServletResponse get(MemberRole role, String id) {
        return mvc.get().uri(PATH + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange().getResponse();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static JsonNode body(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString());
    }

    private static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode json = body(response);
        assertThat(json.at("/dataHeader/resultCode").asString()).isEqualTo(code);
        assertThat(json.get("dataBody").isNull()).isTrue();
        assertThat(response.getContentAsString()).doesNotContain("synthetic-private", "ASSISTANT_FINDING_EXPLANATION", "JOB_0", "Exception", "Unexpected", "Cannot");
    }
}
