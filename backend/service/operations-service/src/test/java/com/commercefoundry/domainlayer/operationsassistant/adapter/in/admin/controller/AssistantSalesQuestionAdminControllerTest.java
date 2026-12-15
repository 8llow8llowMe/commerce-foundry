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
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception.AssistantSalesQuestionExceptionHandler;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 어드민 운영 비서 질문 접수 · 조회 API 의 HTTP 계약 (#224). 실제 Facade · Presenter · 예외 핸들러를 쓰고 작업 엔진과 감사만 대역으로 둔다 —
 * 상태 · 헤더 · 오류 코드 · 권한 순서 · 응답에 내부 정보가 없는지를 본다. 실제 저장과 outbox 는 {@code AssistantSalesQuestionAdminHttpPostgresTest} 가 본다.
 * 테스트 값은 모두 가짜다.
 */
@WebMvcTest(AssistantSalesQuestionAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, AssistantSalesQuestionFacade.class, JobConcurrentRegistrationProcessor.class,
    AssistantSalesQuestionAdminPresenter.class, AssistantSalesQuestionExceptionHandler.class, AssistantSalesQuestionAdminControllerTest.Fixtures.class})
class AssistantSalesQuestionAdminControllerTest {

    private static final String PATH = "/api/v1/admin/assistant/questions";
    private static final String KEY = "11f0a000-0000-4000-8000-00000000000a";
    private static final String BODY = "{\"periodType\":\"DAILY\",\"date\":\"2026-11-29\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}";
    private static final long QUESTION_ID = 9007199254740993L;
    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Seoul");
    // 매장 시간대 2026-11-30 23:59:59 — 11-29 는 끝났고 11-30 은 끝나지 않았다
    private static final Instant NOW = Instant.parse("2026-11-30T14:59:59Z");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private JobRegistrationProcessor registration;

    @MockitoBean
    private JobContextReadProcessor jobs;

    @MockitoBean
    private AssistantSalesQuestionSourceFacade sourceReads;

    @MockitoBean
    private OperationsAdminAuditProcessor audit;

    @MockitoBean
    private OperationsAssistantProperties assistantProperties;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, STORE_ZONE);
        }

        @Bean
        SalesReportProperties salesReportProperties() {
            return new SalesReportProperties(false, STORE_ZONE, null, false);
        }
    }

    @BeforeEach
    void enableSubmission() {
        when(assistantProperties.questionSubmissionEnabled()).thenReturn(true);
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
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

    private void registerAnswers(boolean created, String storedPayload) {
        when(registration.register(any())).thenAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            String payload = storedPayload == null ? request.payloadJson() : storedPayload;
            var job = Job.register(QUESTION_ID, request.type(), payload, request.dedupKey(), request.requestedByMemberId(), 0, NOW, 2);
            return new JobRegistration(job, created);
        });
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
        assertThat(response.getContentAsString()).doesNotContain(AssistantSalesQuestionFacade.JOB_TYPE, "JOB_0", "assistant-sales-question", "Exception");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("REPORT_READ 운영자는 202 · Location · no-store 와 문자열 질문 아이디를 받고, 응답에 작업 종류 · 요청 키가 없다")
    void acceptsAQuestion(MemberRole role) throws Exception {
        registerAnswers(true, null);

        var response = post(role, KEY.toUpperCase(), BODY);

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isEqualTo(PATH + "/" + QUESTION_ID);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode data = body(response).get("dataBody");
        assertThat(data.get("questionId").isString()).isTrue();
        assertThat(data.get("questionId").asString()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(data.get("replayed").asBoolean()).isFalse();
        assertThat(data.at("/periodType/code").asString()).isEqualTo("DAILY");
        assertThat(data.get("startDate").asString()).isEqualTo("2026-11-29");
        assertThat(data.get("endDate").asString()).isEqualTo("2026-11-29");
        assertThat(data.get("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(data.get("currency").asString()).isEqualTo("KRW");
        assertThat(response.getContentAsString())
            .doesNotContain(AssistantSalesQuestionFacade.JOB_TYPE, KEY, KEY.toUpperCase(), "9250000000000002", "payload", "dedup");
        verify(registration).register(any());
        verify(audit).assistantQuestionSubmitted(TestTokens.MEMBER_ID, QUESTION_ID, true);
    }

    @Test
    @DisplayName("같은 키 · 같은 입력의 진행 중 질문은 그 아이디를 replayed=true 로 돌려준다")
    void replaysTheSameActiveQuestion() throws Exception {
        registerAnswers(false, null);

        var response = post(MemberRole.MANAGER, KEY, BODY);

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isEqualTo(PATH + "/" + QUESTION_ID);
        JsonNode data = body(response).get("dataBody");
        assertThat(data.get("questionId").asString()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(data.get("replayed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("같은 키의 진행 중 질문과 입력이 다르면 409 OPERATIONS_ASSISTANT_002 이고 아이디를 내지 않는다")
    void rejectsADifferentInputUnderTheSameKey() throws Exception {
        registerAnswers(false, "{\"synthetic\":\"other-input\"}");

        var response = post(MemberRole.MANAGER, KEY, BODY);

        assertError(response, 409, "OPERATIONS_ASSISTANT_002");
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isNull();
        assertThat(response.getContentAsString()).doesNotContain(Long.toString(QUESTION_ID), "other-input");
        verify(audit).assistantQuestionSubmitted(TestTokens.MEMBER_ID, null, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-uuid", "11f0a00000004000800000000000000a", "11f0a000-0000-4000-8000-00000000000", "{11f0a000-0000-4000-8000-00000000000a}"})
    @DisplayName("Idempotency-Key 형식 오류는 400 OPERATIONS_ASSISTANT_103 이다")
    void rejectsAMalformedRequestKey(String key) throws Exception {
        assertError(post(MemberRole.MANAGER, key, BODY), 400, "OPERATIONS_ASSISTANT_103");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("Idempotency-Key 누락은 400 OPERATIONS_ASSISTANT_103 이다")
    void rejectsAMissingRequestKey() throws Exception {
        assertError(post(MemberRole.MANAGER, null, BODY), 400, "OPERATIONS_ASSISTANT_103");
        verifyNoInteractions(registration, audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}",
        "{\"periodType\":\"YEARLY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"daily\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"date\":\"2026-02-30\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"date\":\"20261129\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"WEEKLY\",\"date\":\"9999-12-31\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"date\":\"0000-12-31\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"currency\":\"JPY\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"0\"}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9223372036854775808\"}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"abc\"}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":[1]}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":9250000000000002}",
        "{\"periodType\":\"DAILY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":9250000000000002.0}",
        "{\"periodType\":true,\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"date\":20261129,\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",\"currency\":{\"code\":\"KRW\"},\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"QUARTERLY\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
        "{\"periodType\":\"DAILY\",",
        "[]"
    })
    @DisplayName("본문 형식 · 값 오류는 400 OPERATIONS_ASSISTANT_102 이고 예외 원문을 내지 않는다")
    void rejectsMalformedQuestionInput(String body) throws Exception {
        var response = post(MemberRole.MANAGER, KEY, body);
        assertError(response, 400, "OPERATIONS_ASSISTANT_102");
        assertThat(response.getContentAsString()).doesNotContain("Unexpected", "Cannot", "순매출 질문 입력이", "IllegalArgument", "Text token");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("본문이 없으면 400 OPERATIONS_ASSISTANT_102 이다")
    void rejectsAMissingBody() throws Exception {
        assertError(post(MemberRole.MANAGER, KEY, null), 400, "OPERATIONS_ASSISTANT_102");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("매장 시간대에서 끝나지 않은 기간은 400 OPERATIONS_ASSISTANT_104 다")
    void rejectsAnUnfinishedPeriod() throws Exception {
        String body = "{\"periodType\":\"DAILY\",\"date\":\"2026-11-30\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}";
        assertError(post(MemberRole.MANAGER, KEY, body), 400, "OPERATIONS_ASSISTANT_104");
        verifyNoInteractions(registration);
        verify(audit).assistantQuestionSubmitted(TestTokens.MEMBER_ID, null, false);
    }

    @Test
    @DisplayName("접수 플래그가 꺼져 있으면 입력 검증 · 등록 전에 503 OPERATIONS_ASSISTANT_502 다")
    void rejectsWhileSubmissionIsDisabled() throws Exception {
        when(assistantProperties.questionSubmissionEnabled()).thenReturn(false);

        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_502");
        assertError(post(MemberRole.MANAGER, null, null), 503, "OPERATIONS_ASSISTANT_502");
        verifyNoInteractions(registration);
    }

    @Test
    @DisplayName("처리기가 등록되지 않았으면(UNKNOWN_JOB_TYPE) 503 OPERATIONS_ASSISTANT_502 이고 작업 종류 이름을 내지 않는다")
    void hidesAnUnregisteredHandler() throws Exception {
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.UNKNOWN_JOB_TYPE, AssistantSalesQuestionFacade.JOB_TYPE));

        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_502");
        verify(audit).assistantQuestionSubmitted(TestTokens.MEMBER_ID, null, false);
    }

    @Test
    @DisplayName("동시 등록에서 지면 이긴 활성 질문을 다시 읽어 같은 입력이면 replayed=true 로 그 아이디를 돌려준다")
    void joinsTheWinnerOfAConcurrentRegistration() throws Exception {
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(any(), any())).thenAnswer(invocation -> Optional.of(Job.register(QUESTION_ID, invocation.getArgument(0),
            "{\"metric\":\"NET_SALES\",\"periodType\":\"DAILY\",\"startDate\":\"2026-11-29\",\"endDate\":\"2026-11-29\",\"zone\":\"Asia/Seoul\","
                + "\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"9250000000000002\"}",
            invocation.getArgument(1), TestTokens.MEMBER_ID, 0, NOW, 2)));

        var response = post(MemberRole.MANAGER, KEY, BODY);

        assertThat(response.getStatus()).isEqualTo(202);
        JsonNode data = body(response).get("dataBody");
        assertThat(data.get("questionId").asString()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(data.get("replayed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("동시 등록 충돌 뒤 이긴 질문이 이미 끝났으면 503 OPERATIONS_ASSISTANT_503 이다 — 같은 키로 다시 보내면 새로 접수된다")
    void asksToRetryWhenTheConcurrentWinnerAlreadyFinished() throws Exception {
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(any(), any())).thenReturn(Optional.empty());

        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_503");
        verify(audit).assistantQuestionSubmitted(TestTokens.MEMBER_ID, null, false);
    }

    @Test
    @DisplayName("접수 중 저장소 · 트랜잭션 실패는 503 OPERATIONS_ASSISTANT_503, 조회 중 저장소 실패는 기존 503 OPERATIONS_ASSISTANT_501 이다")
    void distinguishesSubmitAndReadStorageFailures() throws Exception {
        when(registration.register(any())).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"),
            new CannotCreateTransactionException("synthetic-private-tx"));
        var storage = post(MemberRole.MANAGER, KEY, BODY);
        assertError(storage, 503, "OPERATIONS_ASSISTANT_503");
        assertThat(storage.getContentAsString()).doesNotContain("synthetic-private-sql");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_503");

        when(jobs.findById(anyLong())).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"));
        var read = mvc.get().uri(PATH + "/" + QUESTION_ID).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER)).exchange().getResponse();
        assertError(read, 503, "OPERATIONS_ASSISTANT_501");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"STAFF", "CUSTOMER"})
    @DisplayName("REPORT_READ 가 없으면 키 · 본문 오류나 플래그보다 먼저 403 SECURITY_005 이고 등록 · 감사하지 않는다")
    void forbidsWithoutReportRead(MemberRole role) throws Exception {
        SecurityEnvelopeAssertions.assertEnvelope(post(role, KEY, BODY), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(post(role, null, "{}"), SecurityErrorCode.FORBIDDEN);
        when(assistantProperties.questionSubmissionEnabled()).thenReturn(false);
        SecurityEnvelopeAssertions.assertEnvelope(post(role, KEY, BODY), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("토큰이 없으면 401 SECURITY_001 이다")
    void anonymousIsUnauthorized() {
        var response = mvc.post().uri(PATH).header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(BODY).exchange().getResponse();
        SecurityEnvelopeAssertions.assertEnvelope(response, SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("다른 경로 · 메서드는 열지 않는다 — POST /{questionId} 와 GET 컬렉션은 핸들러가 없다")
    void exposesOnlyTheCollectionPost() {
        var postItem = mvc.post().uri(PATH + "/" + QUESTION_ID).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))
            .header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(BODY).exchange().getResponse();
        var getCollection = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER)).exchange().getResponse();
        assertThat(postItem.getStatus()).isIn(404, 405);
        assertThat(getCollection.getStatus()).isIn(404, 405);
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("감사 선언 — 접수 핸들러는 @AdminAudited(ASSISTANT_QUESTION_SUBMIT) 를 단다")
    void submitDeclaresAudit() throws Exception {
        var handler = AssistantSalesQuestionAdminController.class.getMethod("submit", com.commercefoundry.security.principal.MemberPrincipal.class,
            String.class, com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantSalesQuestionSubmitRequest.class);
        assertThat(handler.getAnnotation(AdminAudited.class)).isNotNull();
        assertThat(handler.getAnnotation(AdminAudited.class).action()).isEqualTo("ASSISTANT_QUESTION_SUBMIT");
        assertThat(Optional.ofNullable(handler.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class)))
            .hasValueSatisfying(preAuthorize -> assertThat(preAuthorize.value()).isEqualTo(com.commercefoundry.security.principal.AdminAuthority.REPORT_READ));
    }
}
