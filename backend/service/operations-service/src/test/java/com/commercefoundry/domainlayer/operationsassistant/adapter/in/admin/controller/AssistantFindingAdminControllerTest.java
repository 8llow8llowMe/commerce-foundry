package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception.AssistantFindingExceptionHandler;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantFindingAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingAdminFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.AuthorizationExpressions;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * 어드민 운영 비서 탐지 결과 목록 API 의 HTTP 계약 (#224 P3-1). 실제 Facade · Processor · Presenter · 예외 핸들러를 쓰고 조회 포트만 대역으로 둔다 —
 * 역할별 200 · 401 · 403, URL 단계 권한 식(종류별 조회 권한 전체), 기본 조건, 응답 칸(문자열 아이디 · 메타데이터 · 콘솔 경로 · 내부 칸 없음), 검증 코드, 저장소 실패 503, {@code no-store} 를 본다.
 * 실제 질의는 {@code AssistantFindingPersistenceContract} 가 본다. 값은 모두 가짜다.
 */
@WebMvcTest(AssistantFindingAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, AssistantFindingAdminFacade.class, AssistantFindingQueryProcessor.class,
    AssistantFindingTypePolicy.class, AssistantFindingAdminPresenter.class, AssistantFindingExceptionHandler.class, AssistantFindingAdminControllerTest.Fixtures.class})
class AssistantFindingAdminControllerTest {

    private static final String PATH = "/api/v1/admin/assistant/findings";
    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final long FINDING_ID = 9007199254740993L;
    private static final long ORDER_ID = 9007199254740995L;
    private static final long PAYMENT_ID = 9007199254740997L;
    private static final long MEMBER_ID = 9007199254740999L;
    /** SETTLEMENT_READ 가 없는 역할이 보는 종류. */
    private static final EnumSet<AssistantFindingType> WITHOUT_PAYMENTS =
        EnumSet.of(AssistantFindingType.OVERDUE_FULFILLMENT, AssistantFindingType.UNRESOLVED_RETURN, AssistantFindingType.REPEATED_CANCELLATION,
            AssistantFindingType.HIGH_VALUE_ORDER, AssistantFindingType.SHARED_SHIPPING_ADDRESS);

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private AssistantFindingQueryPort queryPort;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        /** 스캔과 모든 종류가 켜져 있다. */
        @Bean
        AssistantFindingProperties assistantFindingProperties() {
            return new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null),
                new AssistantFindingProperties.OverdueFulfillment(true, null, null, null, null, null),
                new AssistantFindingProperties.UnresolvedReturn(true, null, null, null, null, null, null),
                new AssistantFindingProperties.PaymentUnknownStuck(true, null, null),
                new AssistantFindingProperties.RepeatedCancellation(true, null, null, null),
                new AssistantFindingProperties.HighValueOrder(true, null, null, null, null),
                new AssistantFindingProperties.SharedShippingAddress(true, null, null, null),
                new AssistantFindingProperties.PaymentFailureSpike(true, null, null, null, null));
        }
    }

    private MvcTestResult get(String uri, MemberRole role) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private void givenFindings(AssistantFinding... findings) {
        given(queryPort.findPage(any(), any(), anyInt(), anyInt()))
            .willAnswer(call -> new PageImpl<>(List.of(findings), PageRequest.of(call.getArgument(2), call.getArgument(3)), findings.length));
    }

    private static AssistantFinding overdue() {
        var item = new AssistantFindingObservation.Item(ORDER_ID, NOW.minusSeconds(49 * 3600), 1, AssistantFinding.Severity.WARNING);
        return AssistantFinding.open(FINDING_ID, AssistantFindingType.OVERDUE_FULFILLMENT, item, NOW);
    }

    private static void assertFail(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("운영자 역할 전체가 200 이고, 기본 조건은 OPEN · 보이는 종류(SETTLEMENT_READ 가 있는 ADMIN · OWNER 는 결제 결과 미확정 · 결제 실패 급증 포함) · page 0 · size 20 이다")
    void operatorsReadOpenFindingsByDefault(MemberRole role) {
        givenFindings();

        MvcTestResult result = get(PATH, role);

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var expected = role == MemberRole.ADMIN || role == MemberRole.OWNER ? EnumSet.allOf(AssistantFindingType.class) : WITHOUT_PAYMENTS;
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, expected, 0, 20);
    }

    @Test
    @DisplayName("결제 결과 미확정 행은 결제 아이디를 sourceId 로만 주고 linkPath 는 결제 목록 결과 미확정 필터 /admin/payments?status=UNKNOWN 고정이다")
    void stuckPaymentLinksToThePaymentList() {
        var item = new AssistantFindingObservation.Item(PAYMENT_ID, NOW.minusSeconds(2 * 3600), 2, AssistantFinding.Severity.CRITICAL);
        givenFindings(AssistantFinding.open(FINDING_ID, AssistantFindingType.PAYMENT_UNKNOWN_STUCK, item, NOW));

        MvcTestResult result = get(PATH + "?type=PAYMENT_UNKNOWN_STUCK", MemberRole.OWNER);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("PAYMENT_UNKNOWN_STUCK");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo(Long.toString(PAYMENT_ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/payments?status=UNKNOWN");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].severity.code").isEqualTo("CRITICAL");
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.of(AssistantFindingType.PAYMENT_UNKNOWN_STUCK), 0, 20);
    }

    @Test
    @DisplayName("결제 실패 급증 행의 sourceId 는 통화의 고정 값(달러 2)이고 linkPath 는 결제 목록 결제 실패 필터 /admin/payments?status=FAILED 고정이다 — 건수 · 비율 칸은 없다")
    void paymentFailureSpikeLinksToTheFailedPaymentList() throws Exception {
        var item = new AssistantFindingObservation.Item(2L, NOW.minusSeconds(300), 1, AssistantFinding.Severity.WARNING);
        givenFindings(AssistantFinding.open(FINDING_ID, AssistantFindingType.PAYMENT_FAILURE_SPIKE, item, NOW));

        MvcTestResult result = get(PATH + "?type=PAYMENT_FAILURE_SPIKE", MemberRole.OWNER);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("PAYMENT_FAILURE_SPIKE");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.name").isEqualTo("결제 실패 급증");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo("2");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/payments?status=FAILED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].severity.code").isEqualTo("WARNING");
        assertThat(result.getResponse().getContentAsString()).doesNotContainIgnoringCase("OrderCount", "currency", "rate");
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.of(AssistantFindingType.PAYMENT_FAILURE_SPIKE), 0, 20);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("고액 주문 행은 ORDER_READ 운영자 모두 보고, linkPath 는 그 주문의 상세다 — 금액 칸은 없다")
    void highValueOrderLinksToTheOrderDetail(MemberRole role) throws Exception {
        long orderId = 9_007_199_254_740_995L;
        var item = new AssistantFindingObservation.Item(orderId, NOW.minusSeconds(3 * 3600), 1, AssistantFinding.Severity.WARNING);
        givenFindings(AssistantFinding.open(FINDING_ID, AssistantFindingType.HIGH_VALUE_ORDER, item, NOW));

        MvcTestResult result = get(PATH + "?type=HIGH_VALUE_ORDER", role);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("HIGH_VALUE_ORDER");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.name").isEqualTo("고액 주문");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo(Long.toString(orderId));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/orders/" + orderId);
        assertThat(result.getResponse().getContentAsString()).doesNotContainIgnoringCase("amount");
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.of(AssistantFindingType.HIGH_VALUE_ORDER), 0, 20);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("같은 배송지 여러 계정 행은 ORDER_READ 운영자 모두 보고, linkPath 는 대표 주문의 상세다 — 배송지 · 회원 칸은 없다")
    void sharedShippingAddressLinksToTheRepresentativeOrder(MemberRole role) throws Exception {
        long orderId = 9_007_199_254_740_997L;
        var item = new AssistantFindingObservation.Item(orderId, NOW.minusSeconds(3 * 3600), 1, AssistantFinding.Severity.WARNING);
        givenFindings(AssistantFinding.open(FINDING_ID, AssistantFindingType.SHARED_SHIPPING_ADDRESS, item, NOW));

        MvcTestResult result = get(PATH + "?type=SHARED_SHIPPING_ADDRESS", role);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("SHARED_SHIPPING_ADDRESS");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.name").isEqualTo("같은 배송지 여러 계정");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo(Long.toString(orderId));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/orders/" + orderId);
        assertThat(result.getResponse().getContentAsString()).doesNotContainIgnoringCase("memberId", "memberCount", "postal", "recipient", "phone");
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.of(AssistantFindingType.SHARED_SHIPPING_ADDRESS), 0, 20);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("반복 취소 회원 행은 ORDER_READ 운영자 모두 보고, 회원 아이디를 sourceId 로만 주며 linkPath 는 취소 클레임 목록 /admin/claims?type=CANCELLATION 고정이다")
    void repeatedCancellationLinksToTheCancellationClaims(MemberRole role) {
        var item = new AssistantFindingObservation.Item(MEMBER_ID, NOW.minusSeconds(3 * 3600), 1, AssistantFinding.Severity.WARNING);
        givenFindings(AssistantFinding.open(FINDING_ID, AssistantFindingType.REPEATED_CANCELLATION, item, NOW));

        MvcTestResult result = get(PATH + "?type=REPEATED_CANCELLATION", role);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("REPEATED_CANCELLATION");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.name").isEqualTo("반복 취소 회원");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo(Long.toString(MEMBER_ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/claims?type=CANCELLATION");
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.of(AssistantFindingType.REPEATED_CANCELLATION), 0, 20);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    @DisplayName("SETTLEMENT_READ 가 없는 MANAGER · STAFF 가 결제 결과 미확정을 고르면 403 이 아니라 빈 페이지이고 조회하지 않는다")
    void stuckPaymentsAreInvisibleWithoutSettlementRead(MemberRole role) {
        MvcTestResult result = get(PATH + "?type=PAYMENT_UNKNOWN_STUCK", role);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents").asArray().isEmpty();
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("CUSTOMER 는 403 · SECURITY_005, 토큰이 없으면 401 · SECURITY_001 이고 조회하지 않는다")
    void nonOperatorsAreRejected() {
        SecurityEnvelopeAssertions.assertEnvelope(get(PATH, MemberRole.CUSTOMER).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("항목은 문자열 아이디 · {code, name, description} · 주문 상세 콘솔 경로 · ISO 시각만 담고, 단계 · 알린 단계 · 관측 수 · 버전은 없다")
    void itemCarriesOnlyOperatorFields() {
        givenFindings(overdue());

        MvcTestResult result = get(PATH, MemberRole.STAFF);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].findingId").isEqualTo(Long.toString(FINDING_ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].sourceId").isEqualTo(Long.toString(ORDER_ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("OVERDUE_FULFILLMENT");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.name").isEqualTo("출고 지연 주문");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].status.code").isEqualTo("OPEN");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].status.name").isEqualTo("확인 필요");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].severity.code").isEqualTo("WARNING");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].severity.description").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].linkPath").isEqualTo("/admin/orders/" + ORDER_ID);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].occurredAt").isEqualTo("2026-12-15T02:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].firstDetectedAt").isEqualTo("2026-12-17T03:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].lastSeenAt").isEqualTo("2026-12-17T03:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].resolvedAt").isNull();
        for (String internal : List.of("stage", "alertedStage", "observedCount", "version", "id")) {
            assertThat(result).bodyJson().doesNotHavePath("$.dataBody.contents[0]." + internal);
        }
        assertThat(result).bodyJson().extractingPath("$.dataBody.totalElements").asNumber().isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.page").asNumber().isEqualTo(0);
    }

    @Test
    @DisplayName("URL 단계 식은 운영자 역할 ∧ (모든 종류의 조회 권한 or) 이다 — 종류를 더해 새 권한을 쓰면 식을 고치지 않는 한 실패한다")
    void readAuthorityCoversEveryTypesReadPermission() {
        Set<String> expected = new TreeSet<>();
        for (AssistantFindingType type : AssistantFindingType.values()) {
            expected.add("hasAuthority('" + AssistantFindingTypePolicy.readPermission(type).authority() + "')");
        }
        Set<String> actual = new TreeSet<>();
        Matcher authorities = Pattern.compile("hasAuthority\\('[A-Z_]+'\\)").matcher(AssistantFindingAdminController.READ_AUTHORITY);
        while (authorities.find()) {
            actual.add(authorities.group());
        }

        assertThat(actual).as("식의 기능 권한 = 종류별 조회 권한 전체").isEqualTo(expected);
        assertThat(AssistantFindingAdminController.READ_AUTHORITY).startsWith(AdminAuthority.OPERATOR + " and (").endsWith(")");
        assertThat(AuthorizationExpressions.requiresOperatorAuthority(AssistantFindingAdminController.READ_AUTHORITY)).as("정적 식 규칙 R2").isTrue();
    }

    @ParameterizedTest(name = "type=\"{0}\"")
    @ValueSource(strings = {"", " ", "  "})
    @DisplayName("빈 값 · 공백뿐인 type 은 생략과 같다 — 보이는 종류 전체를 읽는다")
    void blankTypeIsNoFilter(String type) {
        givenFindings();

        MvcTestResult result = mvc.get().uri(PATH).param("type", type).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();

        assertThat(result).hasStatusOk();

        verify(queryPort).findPage(AssistantFinding.Status.OPEN, WITHOUT_PAYMENTS, 0, 20);
    }

    @Test
    @DisplayName("page × size 가 int 를 넘으면 400 · ASSISTANT_FINDING_101 이고 조회하지 않는다 — 경계값은 받는다")
    void pageOffsetBeyondIntIsBadRequest() {
        assertFail(get(PATH + "?page=21474837&size=100", MemberRole.ADMIN), HttpStatus.BAD_REQUEST, "ASSISTANT_FINDING_101");
        verifyNoInteractions(queryPort);

        givenFindings();
        assertThat(get(PATH + "?page=21474836&size=100", MemberRole.ADMIN)).hasStatusOk();
        verify(queryPort).findPage(AssistantFinding.Status.OPEN, EnumSet.allOf(AssistantFindingType.class), 21474836, 100);
    }

    @Test
    @DisplayName("상태 · 종류 · 페이지를 그대로 넘긴다")
    void passesFilters() {
        givenFindings();

        assertThat(get(PATH + "?status=RESOLVED&type=UNRESOLVED_RETURN&page=2&size=100", MemberRole.MANAGER)).hasStatusOk();

        verify(queryPort).findPage(AssistantFinding.Status.RESOLVED, EnumSet.of(AssistantFindingType.UNRESOLVED_RETURN), 2, 100);
    }

    @Test
    @DisplayName("모르는 종류는 403 이 아니라 빈 페이지 200 이고 조회하지 않는다")
    void unknownTypeIsAnEmptyPage() {
        MvcTestResult result = get(PATH + "?type=LOW_STOCK&page=1&size=10", MemberRole.OWNER);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.dataBody.totalElements").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.page").asNumber().isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.size").asNumber().isEqualTo(10);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
        "?status=DONE | ASSISTANT_FINDING_100",
        "?status=open | ASSISTANT_FINDING_100",
        "?page=-1 | ASSISTANT_FINDING_101",
        "?size=0 | ASSISTANT_FINDING_102",
        "?size=101 | ASSISTANT_FINDING_102",
        "?type=overdue | ASSISTANT_FINDING_103",
        "?type=_OVERDUE | ASSISTANT_FINDING_103",
        "?type=OVERDUE-FULFILLMENT | ASSISTANT_FINDING_103",
        "?page=abc | ASSISTANT_FINDING_198",
        "?size=x | ASSISTANT_FINDING_198"
    })
    @DisplayName("파라미터 검증 코드 — 400 · no-store 이고 조회하지 않는다")
    void invalid(String query, String code) {
        assertFail(get(PATH + query, MemberRole.ADMIN), HttpStatus.BAD_REQUEST, code);
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("종류 코드는 48자까지 받고 49자면 400 · ASSISTANT_FINDING_103 이다")
    void typeCodeIsAtMostFortyEightCharacters() {
        assertThat(get(PATH + "?type=A" + "B".repeat(47), MemberRole.ADMIN)).hasStatusOk();
        verifyNoInteractions(queryPort);
        assertFail(get(PATH + "?type=A" + "B".repeat(48), MemberRole.ADMIN), HttpStatus.BAD_REQUEST, "ASSISTANT_FINDING_103");
    }

    @Test
    @DisplayName("저장소 · 트랜잭션 실패는 503 · ASSISTANT_FINDING_501 이고 예외 원문을 싣지 않는다")
    void storageFailureIsServiceUnavailable() throws Exception {
        given(queryPort.findPage(any(), any(), anyInt(), anyInt())).willThrow(new DataAccessResourceFailureException("db-host-internal down"));
        MvcTestResult dataAccess = get(PATH, MemberRole.ADMIN);
        assertFail(dataAccess, HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_FINDING_501");
        assertThat(dataAccess.getResponse().getContentAsString()).doesNotContain("db-host-internal");

        willThrow(new CannotCreateTransactionException("pool exhausted")).given(queryPort).findPage(any(), any(), anyInt(), anyInt());
        assertFail(get(PATH, MemberRole.ADMIN), HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_FINDING_501");
    }
}
