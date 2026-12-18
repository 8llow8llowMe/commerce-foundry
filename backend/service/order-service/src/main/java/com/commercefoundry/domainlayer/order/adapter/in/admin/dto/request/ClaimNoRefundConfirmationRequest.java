package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.order.application.command.ClaimNoRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 어드민 '환불 없음' 수동 확정 (#795) — 운영자가 본 상세 화면의 버전 · 확인 메모 · 확인 출처 · 되돌릴 수 없음 확인. 관리자 아이디는 JWT 에서만 오고 본문 칸이 없다.
 *
 * <p><b>{@code reason} 은 payment 수동 봉인의 근거 메모이자 클레임 결정 사유다</b> — 다듬지 않고(trim · 정규화 없이) 그대로 보낸다. payment 가 같은 클레임의 재호출을
 * 최초 메모 문자열과 정확히 대조하기 때문이다. 그래서 금지 문자 검사는 payment {@code ManualNoRefundEvidence.MEMO_PATTERN} 과 같은 문자열({@link #MEMO_PATTERN}),
 * 길이는 같은 200자({@link #MEMO_MAX_LENGTH})다 — 두 값이 같은지는 {@code ClaimAdminControllerTest} 가 payment 소스와 대조한다. 비었음은 다른 결정 DTO 와 같은
 * 기준({@code ORDER_170})이다. 공백만인 값에 금지 문자가 섞이면 {@code ORDER_151} 이 먼저 나올 수 있다 — 어느 쪽이든 아무것도 기록되지 않는다.
 *
 * <p>{@code evidenceSource} 는 문자열로 받아 검증한다 — 없거나 {@code PG_CONSOLE} 정확 일치가 아니면 400 {@code ORDER_178} 이다(enum 역직렬화 폴백 {@code ORDER_100}
 * 으로 새지 않게, {@link ClaimRefundConfirmationRequest#channel()} 과 같은 방식). {@code irreversibleAcknowledged} 는 true 만 받는다(없음 · false 는 {@code ORDER_179}).
 *
 * <p>{@link #toString()} 에 {@code reason} 을 싣지 않는다 — 메모 원문을 로그에 남기지 않는다.
 */
@Schema(description = "클레임 '환불 없음' 수동 확정")
public record ClaimNoRefundConfirmationRequest(
    @Schema(description = "상세 조회 응답의 recovery.version", example = "3")
    @NotNull(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    @PositiveOrZero(message = OrderValidationMessage.CLAIM_EXPECTED_VERSION)
    Long expectedVersion,

    @Schema(description = "확인 메모 (1~200자) — 결제 기록의 확인 근거이자 클레임 결정 사유로 그대로 남는다. 재시도할 때는 글자 하나 바꾸지 않고 같은 메모를 보낸다. "
        + "고객 개인정보 · 계좌번호 · 결제키를 적지 않는다", example = "결제사 관리자 화면에서 이 취소의 환불 내역 없음 확인")
    @NotBlank(message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Pattern(regexp = "(?s).*\\P{javaWhitespace}.*", message = OrderValidationMessage.CLAIM_DECISION_REASON_REQUIRED)
    @Size(max = ClaimNoRefundConfirmationRequest.MEMO_MAX_LENGTH, message = OrderValidationMessage.REASON_LENGTH_MAX)
    @Pattern(regexp = ClaimNoRefundConfirmationRequest.MEMO_PATTERN, message = OrderValidationMessage.REASON_INVALID_CHARACTER)
    String reason,

    @Schema(description = "무환불을 확인한 출처 — PG_CONSOLE(결제사 관리자 화면)만 받는다", example = "PG_CONSOLE", allowableValues = {"PG_CONSOLE"},
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_NO_REFUND_EVIDENCE_SOURCE)
    @Pattern(regexp = "PG_CONSOLE", message = OrderValidationMessage.CLAIM_NO_REFUND_EVIDENCE_SOURCE)
    String evidenceSource,

    @Schema(description = "결제 쪽 '환불 없음' 봉인은 되돌릴 수 없다는 확인 — true 만 받는다", example = "true", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = OrderValidationMessage.CLAIM_NO_REFUND_IRREVERSIBLE_ACKNOWLEDGED)
    @AssertTrue(message = OrderValidationMessage.CLAIM_NO_REFUND_IRREVERSIBLE_ACKNOWLEDGED)
    Boolean irreversibleAcknowledged
) {

    /** payment {@code ManualNoRefundEvidence.MEMO_PATTERN} 과 같은 문자열이다 — 제어(Cc) · 대리(Cs) · 서식(Cf) 문자와 줄 · 문단 구분자(Zl · Zp)를 받지 않는다. */
    public static final String MEMO_PATTERN = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*";
    /** payment {@code ManualNoRefundEvidence.MEMO_MAX_LENGTH} 와 같다. */
    public static final int MEMO_MAX_LENGTH = 200;

    /** 검증을 통과한 뒤에만 부른다. */
    public ClaimNoRefundConfirmationCommand toCommand(long claimId) {
        return new ClaimNoRefundConfirmationCommand(claimId, expectedVersion, reason, ManualNoRefundSource.valueOf(evidenceSource));
    }

    @Override
    public String toString() {
        return "ClaimNoRefundConfirmationRequest[expectedVersion=%s, evidenceSource=%s, irreversibleAcknowledged=%s]".formatted(expectedVersion, evidenceSource,
            irreversibleAcknowledged);
    }
}
