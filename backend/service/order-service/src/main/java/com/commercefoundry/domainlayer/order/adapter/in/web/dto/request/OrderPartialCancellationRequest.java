package com.commercefoundry.domainlayer.order.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * 결제 후 고객 일부 취소 접수 (#684 PR-4b). 회원 · 금액 계산 입력은 받지 않는다 — 서버가 주문 스냅숏으로 환불액을 계산하고 {@code expectedRefundAmount} 는 대조에만 쓴다.
 * 항목 값(주문에 있는가 · 남은 수량 · 중복)은 서버가 주문을 읽은 뒤 판정한다(400 {@code ORDER_047} · 409 {@code ORDER_048}).
 */
@Schema(description = "일부 취소 접수 — 결제 완료(출고 전) 주문의 일부 상품 · 수량을 취소하고 그만큼 환불받는다")
public record OrderPartialCancellationRequest(

    @Schema(description = "취소 사유 — CHANGE_OF_MIND(단순 변심) · ORDER_MISTAKE(주문 내용 잘못 선택) · PAYMENT_ISSUE(결제 문제) · OTHER(기타)", example = "CHANGE_OF_MIND")
    @NotNull(message = OrderValidationMessage.CANCEL_REASON_REQUIRED)
    OrderCancelReason reason,

    @Schema(description = "취소할 주문 항목 (1~50개, 같은 항목은 한 번만)")
    @NotEmpty(message = OrderValidationMessage.ITEMS_REQUIRED)
    @Size(max = 50, message = OrderValidationMessage.ITEMS_SIZE_MAX)
    List<@NotNull(message = OrderValidationMessage.ITEM_REQUIRED) @Valid Item> items,

    @Schema(description = "미리보기(POST .../partial-cancellations/quotes)에서 본 환불 금액(선택) — refund.refundAmount 를 그대로 보낸다. "
        + "지금 계산과 다르면 접수하지 않고 409(ORDER_051)", nullable = true)
    @Valid
    ExpectedRefundAmount expectedRefundAmount
) {

    public OrderPartialCancellationCommand toCommand(long memberId, long orderId, UUID requestKey) {
        return new OrderPartialCancellationCommand(memberId, orderId, requestKey, reason, items.stream().map(Item::toCommand).toList(),
            expectedRefundAmount == null ? null : Money.of(expectedRefundAmount.amount(), expectedRefundAmount.currency()));
    }

    /** 일부 취소 · 미리보기의 항목 — 미리보기 요청({@link OrderPartialCancellationQuoteRequest})도 같은 모양 · 같은 검증을 쓴다. */
    @Schema(name = "OrderPartialCancellationRequestItem", description = "취소할 항목")
    public record Item(

        @Schema(description = "주문 항목 아이디 — 주문 상세 items[].orderItemId 를 문자열 그대로 보낸다", example = "4611686018427387905")
        @NotNull(message = OrderValidationMessage.RETURN_ITEM_ID_REQUIRED)
        @Positive(message = OrderValidationMessage.RETURN_ITEM_ID_POSITIVE)
        Long orderItemId,

        @Schema(description = "취소할 수량 (1~99). 남은 수량(주문 상세의 quantity − canceledQuantity)을 넘으면 409(ORDER_048)", example = "1")
        @NotNull(message = OrderValidationMessage.QUANTITY_REQUIRED)
        @Min(value = 1, message = OrderValidationMessage.QUANTITY_RANGE)
        @Max(value = 99, message = OrderValidationMessage.QUANTITY_RANGE)
        Integer quantity
    ) {

        OrderPartialCancellationCommand.Item toCommand() {
            return new OrderPartialCancellationCommand.Item(orderItemId, quantity);
        }
    }

    @Schema(name = "OrderPartialCancellationExpectedRefund", description = "금액 — 최소 화폐 단위 정수와 통화")
    public record ExpectedRefundAmount(

        @Schema(description = "최소 화폐 단위 금액 (KRW 는 원, USD 는 센트). 1 이상", example = "37000")
        @NotNull(message = OrderValidationMessage.PARTIAL_CANCEL_EXPECTED_REFUND_AMOUNT)
        @Positive(message = OrderValidationMessage.PARTIAL_CANCEL_EXPECTED_REFUND_AMOUNT)
        Long amount,

        @Schema(description = "통화 (ISO 4217) — 주문 통화. 다르면 409(ORDER_051)", example = "KRW")
        @NotNull(message = OrderValidationMessage.PARTIAL_CANCEL_EXPECTED_REFUND_AMOUNT)
        CurrencyCode currency
    ) {
    }
}
