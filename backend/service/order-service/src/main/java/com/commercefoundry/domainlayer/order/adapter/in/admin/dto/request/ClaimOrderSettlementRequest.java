package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 어드민 주문 정리 실행 (#695 PR-3 · PR-4 반품) — 운영자가 본 미리보기의 버전 · 주문 상태 · 정리 방법과 판단 근거. 버전 · 사유 검증은 {@link ClaimDecisionRequest} 와 같은 기준 ·
 * 같은 코드다.
 *
 * <p>{@code expectedOrderStatus} · {@code expectedAction} 은 문자열로 받아 검증한다 — 없거나 enum 이름 정확 일치가 아니면(소문자 · 공백 포함) 400
 * {@code ORDER_176} · {@code ORDER_177} 이다(enum 역직렬화 실패의 폴백 {@code ORDER_100} 으로 새지 않게, {@link ClaimRefundConfirmationRequest} 와 같은 방식).
 * 허용 값 정규식은 상수로 두고 시험({@code ClaimOrderSettlementRequestTest})이 enum 값 전체와 같음을 고정한다 — enum 에 값이 늘면 시험이 깨진다.
 */
@Schema(description = "클레임 주문 정리")
public record ClaimOrderSettlementRequest(
    @Schema(description = "미리보기 응답의 version", example = "3", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    @PositiveOrZero(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    Long expectedVersion,

    @Schema(description = "미리보기 응답의 orderStatus.code(OrderStatus 이름 정확 일치) — 잠근 주문 상태가 이 값과 다르면 409 ORDER_076", example = "PAID",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_ORDER_SETTLEMENT_EXPECTED_ORDER_STATUS)
    @Pattern(regexp = ClaimOrderSettlementRequest.ORDER_STATUS_PATTERN, message = OrderValidationMessage.CLAIM_ORDER_SETTLEMENT_EXPECTED_ORDER_STATUS)
    String expectedOrderStatus,

    @Schema(description = "미리보기 응답의 action.code — 서버 판정이 이 값과 다르면 409 ORDER_076", example = "CANCEL_ORDER",
        allowableValues = {"CANCEL_ORDER", "RESUME_ORDER", "KEEP_ORDER", "CLOSE_WITHOUT_RESTOCK", "COMPLETE_RETURN", "RESUME_DELIVERED"},
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_ORDER_SETTLEMENT_EXPECTED_ACTION)
    @Pattern(regexp = ClaimOrderSettlementRequest.ACTION_PATTERN, message = OrderValidationMessage.CLAIM_ORDER_SETTLEMENT_EXPECTED_ACTION)
    String expectedAction,

    @Schema(description = "판단 근거 (1~200자) — 예: '결제 관리 화면에서 환불 확인, 주문 취소로 정리'. 고객 개인정보 · 계좌번호를 적지 않는다",
        example = "결제 관리 화면에서 환불 확인, 주문 취소로 정리", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Pattern(regexp = "(?s).*\\P{javaWhitespace}.*", message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Size(max = 200, message = OrderValidationMessage.REASON_LENGTH_MAX)
    @Pattern(regexp = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*|\\p{javaWhitespace}*", message = OrderValidationMessage.REASON_INVALID_CHARACTER)
    String reason
) {
    /** {@link OrderStatus} 이름 전체 — 시험이 enum 과 같음을 고정한다. */
    public static final String ORDER_STATUS_PATTERN = "PENDING_PAYMENT|EXPIRED|PAID|MAKING|PREPARING|SHIPPING|DELIVERED|PURCHASE_CONFIRMED|CANCEL_REQUESTED|CANCELED"
        + "|RETURN_REQUESTED|RETURNED";
    /** {@link Action} 이름 전체 — 시험이 enum 과 같음을 고정한다. */
    public static final String ACTION_PATTERN = "CANCEL_ORDER|RESUME_ORDER|KEEP_ORDER|CLOSE_WITHOUT_RESTOCK|COMPLETE_RETURN|RESUME_DELIVERED";

    /** 검증을 통과한 뒤에만 부른다. */
    public ClaimOrderSettlementCommand toCommand(long claimId) {
        return new ClaimOrderSettlementCommand(claimId, expectedVersion, OrderStatus.valueOf(expectedOrderStatus), Action.valueOf(expectedAction), reason);
    }
}
