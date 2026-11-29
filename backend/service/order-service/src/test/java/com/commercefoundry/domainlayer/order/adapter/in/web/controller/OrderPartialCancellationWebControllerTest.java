package com.commercefoundry.domainlayer.order.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.OrderPartialCancellationWebUseCase;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MockMvcTester.MockMvcRequestBuilder;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 고객 일부 취소 · 환불 미리보기 API 의 HTTP 계약 (#684 PR-4b) — 고객만 · 회원은 토큰에서 · 새 접수 201 / 재생 200 · {@code Idempotency-Key}(198 · 199) ·
 * 본문 검증 코드와 항목 필드 경로 · 업무 거절 코드. 유스케이스는 목이다(판정 · 금액은 {@code OrderPartialCancellationEngineTest}). 테스트 값은 모두 가짜다.
 */
@WebMvcTest(OrderPartialCancellationWebController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class OrderPartialCancellationWebControllerTest {

    private static final String KEY = "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11";
    private static final String URI = "/api/v1/orders/9/partial-cancellations";
    private static final String QUOTE_URI = URI + "/quotes";
    private static final String ITEMS = "\"items\":[{\"orderItemId\":\"4611686018427387905\",\"quantity\":1}]";
    private static final String BODY = "{\"reason\":\"CHANGE_OF_MIND\"," + ITEMS + ",\"expectedRefundAmount\":{\"amount\":37000,\"currency\":\"KRW\"}}";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private OrderPartialCancellationWebUseCase orderPartialCancellationWebUseCase;

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static void assertFailure(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private MvcTestResult post(String uri, String key, String body, String authorization) {
        MockMvcRequestBuilder request = mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header(OrderPartialCancellationWebController.IDEMPOTENCY_KEY_HEADER, key);
        }
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private MvcTestResult request(String key, String body) {
        return post(URI, key, body, bearer(MemberRole.CUSTOMER));
    }

    private MvcTestResult quote(String body) {
        return post(QUOTE_URI, null, body, bearer(MemberRole.CUSTOMER));
    }

    private static OrderPartialCancellationResponse.Refund refund() {
        return new OrderPartialCancellationResponse.Refund(MoneyItem.of(40_000, "KRW"), MoneyItem.of(0, "KRW"), MoneyItem.of(3_000, "KRW"),
            MoneyItem.of(37_000, "KRW"));
    }

    private static OrderPartialCancellationResponse cancellation() {
        return new OrderPartialCancellationResponse("4611686018427387906", "9", CodeNameDescriptionMetadata.of("PAID", "결제 완료", "결제가 완료되었습니다."),
            CodeNameDescriptionMetadata.of("COMPLETED", "처리 완료", "처리 완료"), List.of(new OrderPartialCancellationResponse.Item("4611686018427387905", 1,
                CodeNameDescriptionMetadata.of("CHANGE_OF_MIND", "단순 변심", "단순 변심"))), refund(), Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    @DisplayName("두 경로 모두 관리자 토큰은 403 SECURITY_005, 토큰 없으면 401 SECURITY_001 — 유스케이스에 닿지 않는다")
    void customerOnly() {
        assertFailure(post(URI, KEY, BODY, bearer(MemberRole.ADMIN)), HttpStatus.FORBIDDEN, "SECURITY_005");
        assertFailure(post(URI, KEY, BODY, null), HttpStatus.UNAUTHORIZED, "SECURITY_001");
        assertFailure(post(QUOTE_URI, null, "{" + ITEMS + "}", bearer(MemberRole.ADMIN)), HttpStatus.FORBIDDEN, "SECURITY_005");
        assertFailure(post(QUOTE_URI, null, "{" + ITEMS + "}", null), HttpStatus.UNAUTHORIZED, "SECURITY_001");
        verifyNoInteractions(orderPartialCancellationWebUseCase);
    }

    @Test
    @DisplayName("새 접수는 201, 같은 키 재생은 200 — 토큰의 회원 · 경로의 주문 · 헤더의 키(대문자도 같은 UUID) · 본문 항목 · 사유 · 예상 환불액을 넘기고 응답을 그대로 낸다")
    void createdIs201AndReplayIs200() {
        given(orderPartialCancellationWebUseCase.request(any())).willReturn(new OrderPartialCancellationWebUseCase.Result(true, cancellation()),
            new OrderPartialCancellationWebUseCase.Result(false, cancellation()));

        MvcTestResult created = request(KEY, BODY);
        MvcTestResult replayed = request(KEY.toUpperCase(), BODY);

        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created).bodyJson().extractingPath("$.dataBody.claimId").isEqualTo("4611686018427387906");
        assertThat(created).bodyJson().extractingPath("$.dataBody.orderStatus.code").isEqualTo("PAID");
        assertThat(created).bodyJson().extractingPath("$.dataBody.refund.refundAmount.amount").isEqualTo(37000);
        assertThat(created).bodyJson().extractingPath("$.dataBody.items[0].orderItemId").isEqualTo("4611686018427387905");
        assertThat(replayed).hasStatus(HttpStatus.OK);
        ArgumentCaptor<OrderPartialCancellationCommand> commands = ArgumentCaptor.forClass(OrderPartialCancellationCommand.class);
        verify(orderPartialCancellationWebUseCase, times(2)).request(commands.capture());
        assertThat(commands.getAllValues()).allSatisfy(command -> {
            assertThat(command.memberId()).isEqualTo(TestTokens.MEMBER_ID);
            assertThat(command.orderId()).isEqualTo(9L);
            assertThat(command.requestKey()).isEqualTo(UUID.fromString(KEY));
            assertThat(command.reason()).isEqualTo(OrderCancelReason.CHANGE_OF_MIND);
            assertThat(command.items()).containsExactly(new OrderPartialCancellationCommand.Item(4611686018427387905L, 1));
            assertThat(command.expectedRefund()).isEqualTo(Money.of(37_000, CurrencyCode.KRW));
        });
    }

    @Test
    @DisplayName("예상 환불액은 선택이다 — 없으면 null 로 넘긴다")
    void expectedRefundIsOptional() {
        given(orderPartialCancellationWebUseCase.request(any())).willReturn(new OrderPartialCancellationWebUseCase.Result(true, cancellation()));

        assertThat(request(KEY, "{\"reason\":\"OTHER\"," + ITEMS + "}")).hasStatus(HttpStatus.CREATED);

        ArgumentCaptor<OrderPartialCancellationCommand> command = ArgumentCaptor.forClass(OrderPartialCancellationCommand.class);
        verify(orderPartialCancellationWebUseCase).request(command.capture());
        assertThat(command.getValue().expectedRefund()).isNull();
    }

    @Test
    @DisplayName("미리보기는 200 — 토큰의 회원 · 경로의 주문 · 본문 항목을 넘기고 키 헤더는 받지 않는다")
    void quoteIs200() {
        given(orderPartialCancellationWebUseCase.quote(any())).willReturn(new OrderPartialCancellationQuoteResponse("9",
            List.of(new OrderPartialCancellationQuoteResponse.Item("4611686018427387905", 1)), refund()));

        MvcTestResult result = quote("{" + ITEMS + "}");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refund.shippingFeeRecharge.amount").isEqualTo(3000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refund.refundAmount.currency").isEqualTo("KRW");
        verify(orderPartialCancellationWebUseCase).quote(new OrderPartialCancellationQuoteCommand(TestTokens.MEMBER_ID, 9L,
            List.of(new OrderPartialCancellationCommand.Item(4611686018427387905L, 1))));
    }

    @Test
    @DisplayName("Idempotency-Key 없음 400 ORDER_199, 완전한 UUID 가 아니면(짧은 형식 · 앞 공백 · 쉼표로 둘) 400 ORDER_198 — 유스케이스에 닿지 않는다")
    void idempotencyKeyIsRequiredAndCanonical() {
        assertFailure(request(null, BODY), HttpStatus.BAD_REQUEST, "ORDER_199");
        for (String key : new String[]{"1-1-1-1-1", " " + KEY, "invalid", UUID.randomUUID() + "," + UUID.randomUUID()}) {
            assertFailure(request(key, BODY), HttpStatus.BAD_REQUEST, "ORDER_198");
        }
        verifyNoInteractions(orderPartialCancellationWebUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "사유 없음          | {\"items\":[{\"orderItemId\":\"1\",\"quantity\":1}]}                                         | ORDER_154",
        "모르는 사유        | {\"reason\":\"WHATEVER\",\"items\":[{\"orderItemId\":\"1\",\"quantity\":1}]}                  | ORDER_100",
        "항목 없음          | {\"reason\":\"OTHER\",\"items\":[]}                                                         | ORDER_101",
        "빈 항목            | {\"reason\":\"OTHER\",\"items\":[null]}                                                     | ORDER_103",
        "항목 아이디 없음   | {\"reason\":\"OTHER\",\"items\":[{\"quantity\":1}]}                                           | ORDER_163",
        "항목 아이디 음수   | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"-1\",\"quantity\":1}]}                    | ORDER_164",
        "수량 없음          | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"1\"}]}                                     | ORDER_106",
        "수량 0             | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"1\",\"quantity\":0}]}                     | ORDER_107",
        "수량 100           | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"1\",\"quantity\":100}]}                   | ORDER_107",
        "예상 환불액 0      | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"1\",\"quantity\":1}],\"expectedRefundAmount\":{\"amount\":0,\"currency\":\"KRW\"}} | ORDER_174",
        "예상 환불 통화 없음 | {\"reason\":\"OTHER\",\"items\":[{\"orderItemId\":\"1\",\"quantity\":1}],\"expectedRefundAmount\":{\"amount\":1}} | ORDER_174"
    })
    @DisplayName("접수 본문 검증 — 필드별 코드(사유 154 · 항목 101~103 · 163 · 164 · 106 · 107 · 예상 환불액 174 · 깨진 값 100)이고 유스케이스에 닿지 않는다")
    void requestBodyValidation(String caseName, String body, String code) {
        MvcTestResult result = request(KEY, body.strip());

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code.strip());
        verifyNoInteractions(orderPartialCancellationWebUseCase);
    }

    @Test
    @DisplayName("본문 · 헤더 오류가 함께 있으면 항목 필드 경로(items[0].orderItemId · items[0].quantity)와 헤더 오류를 모두 낸다 — 미리보기도 항목 경로를 낸다")
    void bodyErrorsKeepItemFieldPaths() {
        MvcTestResult both = request("invalid", "{\"reason\":\"OTHER\",\"items\":[{}]}");

        assertThat(both).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(both).bodyJson().extractingPath("$.dataHeader.fieldErrors[*].field").asArray()
            .contains("requestKey", "items[0].orderItemId", "items[0].quantity");
        assertThat(both).bodyJson().extractingPath("$.dataHeader.fieldErrors[*].code").asArray().contains("ORDER_198", "ORDER_163", "ORDER_106");

        MvcTestResult quoted = quote("{\"items\":[{\"orderItemId\":\"1\",\"quantity\":0}]}");
        assertThat(quoted).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(quoted).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_107");
        assertThat(quoted).bodyJson().extractingPath("$.dataHeader.fieldErrors[*].field").asArray().contains("items[0].quantity");
        verifyNoInteractions(orderPartialCancellationWebUseCase);
    }

    @Test
    @DisplayName("주문 아이디가 양수가 아니면 두 경로 모두 400 ORDER_141 이다")
    void orderIdMustBePositive() {
        assertFailure(post("/api/v1/orders/0/partial-cancellations", KEY, BODY, bearer(MemberRole.CUSTOMER)), HttpStatus.BAD_REQUEST, "ORDER_141");
        assertFailure(post("/api/v1/orders/0/partial-cancellations/quotes", null, "{" + ITEMS + "}", bearer(MemberRole.CUSTOMER)), HttpStatus.BAD_REQUEST,
            "ORDER_141");
        verifyNoInteractions(orderPartialCancellationWebUseCase);
    }

    @Test
    @DisplayName("업무 거절은 코드 · 상태 그대로다 — 결제수단 409 ORDER_056 · 닫힘 503 ORDER_035 · 환불액 변경 409 ORDER_051 · 거절된 주문 409 ORDER_055 · 남의 주문 404")
    void domainRejectionsPassThrough() {
        given(orderPartialCancellationWebUseCase.quote(any())).willThrow(new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_NOT_SUPPORTED),
            new OrderException(OrderErrorCode.CANCELLATION_UNAVAILABLE), new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
        given(orderPartialCancellationWebUseCase.request(any())).willThrow(new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_REFUND_CHANGED),
            new OrderException(OrderErrorCode.CANCELLATION_ALREADY_REJECTED));

        assertFailure(quote("{" + ITEMS + "}"), HttpStatus.CONFLICT, "ORDER_056");
        assertFailure(quote("{" + ITEMS + "}"), HttpStatus.SERVICE_UNAVAILABLE, "ORDER_035");
        assertFailure(quote("{" + ITEMS + "}"), HttpStatus.NOT_FOUND, "ORDER_001");
        assertFailure(request(KEY, BODY), HttpStatus.CONFLICT, "ORDER_051");
        assertFailure(request(KEY, BODY), HttpStatus.CONFLICT, "ORDER_055");
    }
}
