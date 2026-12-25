package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.validation.ValidUnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/**
 * 어드민 클레임 수동 환불 확정 (#17 A3 · #693) — 운영자가 본 상세 화면의 버전 · 판단 근거 · 실제로 환불한 경로. 다른 결정(복원 생략 종결 · 반품 거절 · 취소 거절)의
 * {@link ClaimDecisionRequest} 와 나눈 것은 이 동작만 경로를 받기 때문이다 — 버전 · 사유 검증은 그 DTO 와 같은 기준 · 같은 코드다.
 *
 * <p>{@code channel} 은 문자열로 받아 검증한다 — 없거나 {@code PG} · {@code OFF_PG} 정확 일치가 아니면(소문자 · 공백 포함) 400 {@code ORDER_175} 다
 * (enum 역직렬화 실패의 폴백 {@code ORDER_100} 으로 새지 않게, payment {@code PaymentCancelExternalRefundRequest} 와 같은 방식). 버전 · 사유 뒤에 선언해 그쪽 오류가
 * 함께 있으면 그쪽 코드가 먼저다({@code ValidationErrorSupport} 의 선언 순서).
 *
 * <p>{@code refundedOn} · {@code transferReference} 는 대조 불가 결제를 결제사 밖으로 환불했을 때의 선택 근거다 (#879) — 둘 다 없으면 이 칸이 생기기 전과 같다.
 * 문자열로 받아 {@link ValidUnreconciledRefundEvidence} 가 함께 검증한다(하나만 · 형식 위반은 400 {@code ORDER_180} · {@code ORDER_181}). 환불일을 날짜 타입으로 받지 않는 것은
 * 역직렬화 오류가 {@code ORDER_100} 으로 새기 때문이다. {@code channel} 이 {@code PG} 여도 형식만 검증하고 거절하지 않는다 — 결제 기록에 싣지 않을 뿐이다.
 *
 * <p>{@link #toString()} 에 사유 · 이체 확인번호를 싣지 않는다 — 원문을 로그에 남기지 않는다.
 */
@ValidUnreconciledRefundEvidence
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
    String channel,

    @Schema(description = "환불일 (YYYY-MM-DD, 선택) — 결제사 잔액으로 확인할 수 없는 결제(가상계좌 · 해외 통화 등)를 결제사 밖으로 환불했을 때만 이체 확인번호와 함께 보낸다. "
        + "둘 다 생략하거나 둘 다 보낸다(빈 문자열은 400)", example = "2026-01-15", nullable = true)
    String refundedOn,

    @Schema(description = "이체 확인번호 (선택) — 영문 · 숫자 · 하이픈 1~50자, 영문 · 숫자 하나 이상(하이픈만은 400). 환불일과 함께 보낸다. 계좌번호 · 고객 정보를 입력하지 않는다",
        example = "TRANSFER-0001", pattern = ClaimRefundConfirmationRequest.TRANSFER_REFERENCE_PATTERN, nullable = true)
    String transferReference
) {

    /** payment 의 이체 확인번호 형식과 같아야 한다 — 다르면 payment 의 400 이 운영자에게 '결제 기록 이상'으로 보인다. */
    public static final String TRANSFER_REFERENCE_PATTERN = "(?=.*[A-Za-z0-9])[A-Za-z0-9-]{1,50}";

    /** 검증을 통과한 뒤에만 부른다. */
    public ClaimRefundConfirmationCommand toCommand(long claimId) {
        return new ClaimRefundConfirmationCommand(claimId, expectedVersion, reason, ManualRefundChannel.valueOf(channel),
            refundedOn == null ? null : LocalDate.parse(refundedOn), transferReference);
    }

    @Override
    public String toString() {
        return "ClaimRefundConfirmationRequest[expectedVersion=%s, channel=%s, evidence=%s]".formatted(expectedVersion, channel,
            refundedOn == null && transferReference == null ? "absent" : "present");
    }
}
