package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 어드민 클레임 수동 환불 확정 (#17 A3 · #693) — 운영자가 본 상세 화면의 버전 · 판단 근거 · 실제로 환불한 경로. 다른 결정(복원 생략 종결 · 반품 거절 · 취소 거절)의
 * {@link ClaimDecisionRequest} 와 나눈 것은 이 동작만 경로를 받기 때문이다 — 버전 · 사유 검증은 그 DTO 와 같은 기준 · 같은 코드다.
 *
 * <p>{@code channel} 은 문자열로 받아 검증한다 — 없거나 {@code PG} · {@code OFF_PG} 정확 일치가 아니면(소문자 · 공백 포함) 400 {@code ORDER_175} 다
 * (enum 역직렬화 실패의 폴백 {@code ORDER_100} 으로 새지 않게, payment {@code PaymentCancelExternalRefundRequest} 와 같은 방식). 마지막 컴포넌트라 버전 · 사유 오류가
 * 함께 있으면 그쪽 코드가 먼저다({@code ValidationErrorSupport} 의 선언 순서).
 */
@Schema(description = "클레임 수동 환불 확정")
public record ClaimRefundConfirmationRequest(
    @Schema(description = "상세 조회 응답의 recovery.version", example = "3")
    @NotNull(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    @PositiveOrZero(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    Long expectedVersion,

    @Schema(description = "판단 근거 (1~200자) — 예: '결제 관리 화면에서 취소 완료 확인'. 고객 개인정보 · 계좌번호를 적지 않는다", example = "결제 관리 화면에서 취소 완료 확인")
    @NotBlank(message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Pattern(regexp = "(?s).*\\P{javaWhitespace}.*", message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Size(max = 200, message = OrderValidationMessage.REASON_LENGTH_MAX)
    @Pattern(regexp = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*|\\p{javaWhitespace}*", message = OrderValidationMessage.REASON_INVALID_CHARACTER)
    String reason,

    @Schema(description = "실제로 환불한 방법 — PG(결제사 관리자 화면에서 환불) | OFF_PG(계좌 송금 등 결제사 밖 환불). 결제 기록에 이 방법으로 먼저 남긴다",
        example = "PG", allowableValues = {"PG", "OFF_PG"}, requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_REFUND_CHANNEL)
    @Pattern(regexp = "PG|OFF_PG", message = OrderValidationMessage.CLAIM_REFUND_CHANNEL)
    String channel
) {

    /** 검증을 통과한 뒤에만 부른다. */
    public ClaimRefundConfirmationCommand toCommand(long claimId) {
        return new ClaimRefundConfirmationCommand(claimId, expectedVersion, reason, ManualRefundChannel.valueOf(channel));
    }
}
