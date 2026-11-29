package com.commercefoundry.domainlayer.order.adapter.in.web.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.request.OrderPartialCancellationQuoteRequest;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.request.OrderPartialCancellationRequest;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationResponse;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.application.port.in.OrderPartialCancellationWebUseCase;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 결제 후 고객 일부 취소 (#684 PR-4b, {@code order-flow-guide.md} §1-4 · {@code api-design-guide.md} §2-17 "고객 일부 취소"). 고객 전용 — 회원은 토큰 주체이고 남의 주문은
 * 없는 주문처럼 404 다. 경로는 전체 취소({@code POST /api/v1/orders/{orderId}/cancellation})와 같은 주문 하위다.
 *
 * <p>{@code Idempotency-Key} 는 반품 접수({@link OrderReturnWebController})와 같게 완전한 UUID 36자 문자열로 받는다(대소문자 무관, 같은 UUID 로 정규화) — 형식 오류 400
 * {@code ORDER_198}, 누락 400 {@code ORDER_199}. 키 범위는 (주문, 키)다. 경로 제약 때문에 본문 검증도 메서드 검증으로 오는데, {@code OrderExceptionHandler} 가 반품 접수와
 * 같이 본문 필드 경로({@code items[0].quantity})를 살려 답한다.
 */
@Tag(name = "주문 일부 취소", description = "결제 완료 · 출고 전 주문의 일부 상품 취소 — 환불 미리보기 · 접수")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/orders/{orderId}/partial-cancellations")
public class OrderPartialCancellationWebController {

    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private final OrderPartialCancellationWebUseCase orderPartialCancellationWebUseCase;

    @Operation(
        summary = "일부 취소 환불 미리보기",
        description = "고른 상품 · 수량을 취소하면 돌려받을 금액을 계산만 한다 — 아무것도 바꾸지 않는다. 접수와 같은 확인(주문 상태 · 결제수단)을 거치므로 여기서 거절되면 "
            + "접수도 같은 이유로 거절된다. 응답 refund.refundAmount 를 접수 본문 expectedRefundAmount 로 그대로 보낸다. "
            + "남은 상품 금액이 무료배송 기준 아래로 내려가면 배송비를 다시 내므로(refund.shippingFeeRecharge) 그만큼 덜 돌려받는다. "
            + "돌려받을 금액이 없으면 409(ORDER_050 — 함께 취소할 상품을 더 고르거나 전체 취소). "
            + "결제 완료가 아닌 주문 409(ORDER_020 — 상품 준비중 · 제작 중은 전체 취소만), 일부 취소가 안 되는 결제수단 409(ORDER_056), 취소 요청이 거절된 주문 409(ORDER_055), "
            + "항목 오류 400(ORDER_047), 남은 수량 초과 409(ORDER_048), 동시 변경 409(ORDER_025), 일부 취소가 열려 있지 않음 · 결제 확인 실패 503(ORDER_035), "
            + "결제 기록 이상 500(ORDER_033 · ORDER_034), 없거나 남의 주문 404(ORDER_001). 본문 검증 400(items ORDER_101~103 · orderItemId ORDER_163 · ORDER_164 · "
            + "quantity ORDER_106 · ORDER_107 · 깨진 JSON ORDER_100), 주문 아이디 400(ORDER_141)."
    )
    @PreAuthorize("hasRole('CUSTOMER')")
    @PostMapping("/quotes")
    public ResponseEntity<Response<OrderPartialCancellationQuoteResponse>> quote(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "주문 아이디", example = "4611686018427387904")
        @PathVariable @Positive(message = OrderValidationMessage.ORDER_ID_POSITIVE) long orderId,
        @RequestBody @Valid OrderPartialCancellationQuoteRequest request
    ) {
        return ResponseEntity.ok().body(Response.success(orderPartialCancellationWebUseCase.quote(request.toCommand(member.memberId(), orderId))));
    }

    @Operation(
        summary = "일부 취소 접수",
        description = "결제 완료(출고 전) 주문의 일부 상품 · 수량을 취소하고 그만큼 환불한다 — 새 접수 201, 같은 Idempotency-Key · 같은 본문 재요청 200(같은 접수를 지금 상태로, "
            + "환불을 다시 하지 않는다). 환불이 끝나면 orderStatus 가 PAID(남은 상품은 그대로 준비 · 출고) 또는 마지막 수량까지 취소해 CANCELED, 환불 처리 중이면 "
            + "CANCEL_REQUESTED(취소 처리 중 — 그동안 주문 전체의 출고가 잠시 멈추고 자동으로 이어 간다)다. 응답 유실 · 5xx · 409(ORDER_025) 뒤에는 같은 키 · 같은 본문으로 "
            + "다시 보내고, 그 밖의 4xx 뒤에는 새 키를 쓴다. 같은 키 다른 본문 409(ORDER_049), 미리보기와 환불 금액이 달라짐 409(ORDER_051 — 미리보기를 다시 받는다), "
            + "그 밖의 거절은 미리보기와 같다(ORDER_020 · 025 · 033 · 034 · 035 · 047 · 048 · 050 · 055 · 056 · 001). 환불 결과를 주문에 반영하지 못하면 503(ORDER_036 — "
            + "실패가 아니며 주문 상태를 다시 확인). 본문 검증 400(사유 ORDER_154 · 모르는 사유 ORDER_100 · expectedRefundAmount ORDER_174 · 항목은 미리보기와 같다), "
            + "헤더 없음 400(ORDER_199) · 완전한 UUID 아님 400(ORDER_198)."
    )
    @PreAuthorize("hasRole('CUSTOMER')")
    @PostMapping
    public ResponseEntity<Response<OrderPartialCancellationResponse>> request(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "주문 아이디", example = "4611686018427387904")
        @PathVariable @Positive(message = OrderValidationMessage.ORDER_ID_POSITIVE) long orderId,
        @Parameter(description = "주문별 멱등 접수 키 (완전한 UUID 36자). 같은 일부 취소의 재시도에는 같은 값을 보낸다", example = "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11")
        @RequestHeader(IDEMPOTENCY_KEY_HEADER)
        @Pattern(regexp = UUID_PATTERN, message = OrderValidationMessage.IDEMPOTENCY_KEY_FORMAT)
        String requestKey,
        @RequestBody @Valid OrderPartialCancellationRequest request
    ) {
        OrderPartialCancellationWebUseCase.Result result = orderPartialCancellationWebUseCase.request(
            request.toCommand(member.memberId(), orderId, UUID.fromString(requestKey)));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(Response.success(result.cancellation()));
    }
}
