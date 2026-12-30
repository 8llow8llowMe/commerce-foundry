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
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request.AssistantSalesInquirySubmitRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception.AssistantSalesInquiryExceptionHandler;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesInquiryAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.AnswerPeriod;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.CurrencyAnswer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Kind;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.PeriodCode;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Row;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.UnsupportedReason;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesInquiryFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryAnswerProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
 * 매출 문장 문의 접수 · 조회 API 의 HTTP 계약. 실제 Facade · Presenter · 예외 핸들러를 쓰고 작업 엔진과 감사만 대역이다. 접수 규칙과 상태 매핑은
 * {@code AssistantSalesInquiryFacadeTest} 가 본다. 값은 모두 가짜다.
 */
@WebMvcTest(AssistantSalesInquiryAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, AssistantSalesInquiryFacade.class, JobConcurrentRegistrationProcessor.class,
    AssistantSalesInquiryAnswerProcessor.class, AssistantSalesInquiryStorageProcessor.class, AssistantSalesInquiryAdminPresenter.class,
    AssistantSalesInquiryExceptionHandler.class, AssistantSalesInquiryAdminControllerTest.Fixtures.class})
class AssistantSalesInquiryAdminControllerTest {

    private static final String PATH = "/api/v1/admin/assistant/sales-inquiries";
    private static final String KEY = "11f0a000-0000-4000-8000-00000000000a";
    private static final String QUESTION = "합성 질문 지난주 매출";
    private static final String BODY = "{\"question\":\"" + QUESTION + "\"}";
    private static final long INQUIRY_ID = 9007199254740993L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private AssistantSalesInquiryStorageProcessor storage;

    @MockitoBean
    private JobRegistrationProcessor registration;

    @MockitoBean
    private JobContextReadProcessor jobs;

    @MockitoBean
    private OperationsAdminAuditProcessor audit;

    @MockitoBean
    private AssistantSalesInquiryJobProcessor handler;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZONE);
        }

        @Bean
        SalesReportProperties salesReportProperties() {
            return new SalesReportProperties(false, ZONE, null, false);
        }

        @Bean
        AssistantSalesInquiryProperties assistantSalesInquiryProperties() {
            return new AssistantSalesInquiryProperties(true);
        }
    }

    @BeforeEach
    void modelIsPresent() {
        when(handler.modelAvailable()).thenReturn(true);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("REPORT_READ 운영자는 202 · Location · no-store 와 문자열 문의 아이디를 받고, 응답에 질문 문장이 없다")
    void acceptsAnInquiry(MemberRole role) throws Exception {
        when(registration.register(any())).thenAnswer(call -> registered(call.getArgument(0)));

        var response = post(role, KEY, BODY);

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isEqualTo(PATH + "/" + INQUIRY_ID);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(body(response).get("dataBody")).isEqualTo(JSON.readTree("{\"inquiryId\":\"" + INQUIRY_ID + "\",\"replayed\":false}"));
        assertThat(response.getContentAsString()).doesNotContain(QUESTION, KEY);
        verify(audit).assistantSalesInquirySubmitted(TestTokens.MEMBER_ID, INQUIRY_ID, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{", "[]", "\"" + QUESTION + "\"", "{}", "{\"question\":null}", "{\"question\":\"\"}", "{\"question\":\"어제\\n매출\"}",
        "{\"question\":20261230}", "{\"question\":true}", "{\"question\":[\"" + QUESTION + "\"]}", "{\"question\":{\"text\":\"" + QUESTION + "\"}}"
    })
    @DisplayName("깨진 본문 · 문자열이 아닌 질문 · 빈 문장은 400 OPERATIONS_ASSISTANT_105 이고 예외 원문을 내지 않는다")
    void rejectsMalformedBodies(String body) throws Exception {
        var response = post(MemberRole.MANAGER, KEY, body);

        assertError(response, 400, "OPERATIONS_ASSISTANT_105");
        assertThat(response.getContentAsString()).doesNotContain("Unexpected", "Cannot", "token");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("본문이 없으면 105, 요청 키가 없으면 103, 개인정보 표현이 있으면 106 이다")
    void distinguishesInputErrors() throws Exception {
        assertError(post(MemberRole.MANAGER, KEY, null), 400, "OPERATIONS_ASSISTANT_105");
        assertError(post(MemberRole.MANAGER, null, BODY), 400, "OPERATIONS_ASSISTANT_103");
        assertError(post(MemberRole.MANAGER, KEY, "{\"question\":\"010-1234-5678 매출\"}"), 400, "OPERATIONS_ASSISTANT_106");
        verifyNoInteractions(registration, audit);
    }

    @Test
    @DisplayName("같은 키의 진행 중 문의와 문장이 다르면 409 이고 아이디 · 저장된 문장을 내지 않는다")
    void rejectsAnotherQuestionUnderTheSameKey() throws Exception {
        when(registration.register(any())).thenAnswer(call -> {
            JobRequest request = call.getArgument(0);
            return new JobRegistration(Job.register(INQUIRY_ID, request.type(), request.payloadJson().replace("지난주", "지난달"), request.dedupKey(),
                request.requestedByMemberId(), 0, NOW, 2), false);
        });

        var response = post(MemberRole.MANAGER, KEY, BODY);

        assertError(response, 409, "OPERATIONS_ASSISTANT_002");
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isNull();
        assertThat(response.getContentAsString()).doesNotContain(Long.toString(INQUIRY_ID), "지난달");
    }

    @Test
    @DisplayName("모델이 없거나 처리기가 없으면 502, 접수 저장소 실패와 남은 충돌은 503, 조회 저장소 실패는 504 코드다")
    void distinguishesUnavailableStates() throws Exception {
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.UNKNOWN_JOB_TYPE, "ASSISTANT_SALES_INQUIRY"),
            new DataAccessResourceFailureException("synthetic-private-sql"), new CannotCreateTransactionException("synthetic-private-tx"),
            new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(any(), any())).thenReturn(Optional.empty());
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_502");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_503");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_503");
        assertError(post(MemberRole.MANAGER, KEY, BODY), 503, "OPERATIONS_ASSISTANT_503");

        when(jobs.findById(anyLong())).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"));
        assertError(get(MemberRole.MANAGER, Long.toString(INQUIRY_ID)), 503, "OPERATIONS_ASSISTANT_504");

        when(handler.modelAvailable()).thenReturn(false);
        assertError(post(MemberRole.MANAGER, null, null), 503, "OPERATIONS_ASSISTANT_502");
    }

    @Test
    @DisplayName("순위 답은 코드와 이름 · 날짜 · 최소 단위 금액 · 문구 · 안내로 나가고, 질문 문장 · 작업 정보는 없다")
    void returnsARankingAnswer() throws Exception {
        var period = new AnswerPeriod(PeriodCode.LAST_WEEK, LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27), ZONE, false);
        stored(new Answer(Kind.TOP_PRODUCTS, null, period, Evidence.PARTIAL, CurrencyCode.USD, List.of(LocalDate.of(2026, 12, 25)), List.of(),
            List.of(new CurrencyAnswer(CurrencyCode.USD, null, null, List.of(new Row(1, "합성 저고리", 3, 9_007_199_254_740_993L))))));

        var response = get(MemberRole.MANAGER, Long.toString(INQUIRY_ID));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode data = body(response).get("dataBody");
        assertThat(data.get("inquiryId").asString()).isEqualTo(Long.toString(INQUIRY_ID));
        assertThat(data.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        JsonNode answer = data.get("answer");
        assertThat(answer.at("/kind/code").asString()).isEqualTo("TOP_PRODUCTS");
        assertThat(answer.at("/evidence/code").asString()).isEqualTo("PARTIAL");
        assertThat(answer.get("period")).isEqualTo(JSON.readTree("{\"code\":\"LAST_WEEK\",\"name\":\"지난주\",\"startDate\":\"2026-12-21\","
            + "\"endDate\":\"2026-12-27\",\"zone\":\"Asia/Seoul\",\"clamped\":false}"));
        assertThat(answer.get("requestedCurrency").asString()).isEqualTo("USD");
        assertThat(answer.get("periodDays").asInt()).isEqualTo(7);
        assertThat(answer.get("recordedDays").asInt()).isEqualTo(6);
        assertThat(answer.at("/missingDates/0").asString()).isEqualTo("2026-12-25");
        assertThat(answer.at("/currencies/0/netSales").isNull()).isTrue();
        assertThat(answer.at("/currencies/0/rows/0/amount/amount").asLong()).isEqualTo(9_007_199_254_740_993L);
        assertThat(answer.at("/currencies/0/rows/0/amount/currency").asString()).isEqualTo("USD");
        assertThat(answer.get("text").asString()).contains("환불을 빼지 않은 주문 금액");
        assertThat(answer.get("notices").size()).isPositive();
        assertThat(answer.get("answeredAt").asString()).isEqualTo("2026-12-30T01:00:00Z");
        assertThat(response.getContentAsString()).doesNotContain(QUESTION, "askedOn", "assistant-sales-inquiry", "ASSISTANT_SALES_INQUIRY");
    }

    @Test
    @DisplayName("답할 수 없는 질문은 200 SUCCEEDED 이고 이유를 담는다. 읽을 수 없는 결과는 answer 가 null 이다")
    void returnsUnsupportedAndUnreadableResults() throws Exception {
        stored(Answer.unsupported(UnsupportedReason.CHANNEL, null));
        JsonNode answer = body(get(MemberRole.MANAGER, Long.toString(INQUIRY_ID))).at("/dataBody/answer");
        assertThat(answer.at("/kind/code").asString()).isEqualTo("UNSUPPORTED");
        assertThat(answer.at("/unsupportedReason/code").asString()).isEqualTo("CHANNEL");
        assertThat(answer.at("/evidence/code").asString()).isEqualTo("NOT_APPLICABLE");
        assertThat(answer.get("period").isNull()).isTrue();
        assertThat(answer.get("requestedCurrency").isNull()).isTrue();
        assertThat(answer.get("currencies").isEmpty()).isTrue();

        stored("{\"v\":9}");
        JsonNode unreadable = body(get(MemberRole.MANAGER, Long.toString(INQUIRY_ID))).get("dataBody");
        assertThat(unreadable.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(unreadable.get("answer").isNull()).isTrue();
    }

    @Test
    @DisplayName("없는 문의는 404 003, 아이디 형식 오류는 400 101 이다")
    void distinguishesReadErrors() throws Exception {
        when(jobs.findById(anyLong())).thenReturn(Optional.empty());

        assertError(get(MemberRole.MANAGER, "1"), 404, "OPERATIONS_ASSISTANT_003");
        assertError(get(MemberRole.MANAGER, "abc"), 400, "OPERATIONS_ASSISTANT_101");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"STAFF", "CUSTOMER"})
    @DisplayName("REPORT_READ 가 없으면 접수 · 조회 모두 403 이고, 토큰이 없으면 401 이다")
    void requiresReportRead(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(post(role, null, BODY), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(get(role, "bad"), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH + "/1").exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(registration, jobs, audit);
    }

    @Test
    @DisplayName("접수는 새 감사 action 을 선언하고, 두 핸들러 모두 REPORT_READ 다. 본문 DTO 의 toString 에 문장이 없다")
    void declaresAuditAndPermission() throws Exception {
        var submit = AssistantSalesInquiryAdminController.class.getMethod("submit", MemberPrincipal.class, String.class, AssistantSalesInquirySubmitRequest.class);
        var get = AssistantSalesInquiryAdminController.class.getMethod("get", MemberPrincipal.class, String.class);

        assertThat(submit.getAnnotation(AdminAudited.class).action()).isEqualTo("ASSISTANT_SALES_INQUIRY_SUBMIT");
        assertThat(submit.getAnnotation(PreAuthorize.class).value()).isEqualTo(AdminAuthority.REPORT_READ);
        assertThat(get.getAnnotation(PreAuthorize.class).value()).isEqualTo(AdminAuthority.REPORT_READ);
        assertThat(new AssistantSalesInquirySubmitRequest(QUESTION).toString()).doesNotContain(QUESTION);
    }

    private void stored(Answer answer) {
        stored(storage.writeAnswer(answer));
    }

    private void stored(String resultJson) {
        var payload = storage.writeInput(new AssistantSalesInquiryStorageProcessor.Input(QUESTION, LocalDate.of(2026, 12, 30), ZONE));
        var job = Job.register(INQUIRY_ID, "ASSISTANT_SALES_INQUIRY", payload, "assistant-sales-inquiry:key", TestTokens.MEMBER_ID, 0, NOW, 2)
            .claim("worker", NOW, Duration.ofMinutes(1)).succeed(resultJson, NOW);
        when(jobs.findById(INQUIRY_ID)).thenReturn(Optional.of(job));
    }

    private static JobRegistration registered(JobRequest request) {
        return new JobRegistration(
            Job.register(INQUIRY_ID, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 2), true);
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
        assertThat(response.getContentAsString()).doesNotContain(QUESTION, "synthetic-private", "ASSISTANT_SALES_INQUIRY", "JOB_0", "Exception");
    }
}
