package com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "결과 미확정(UNKNOWN) 결제 후보 (상태 체류시간 · 임계값 판정 아님). 결제키 · 금액 · 주문/회원 아이디 · 사유 원문 없음")
public record PaymentUnknownCandidateResponse(

    @Schema(description = "후보 목록. 마지막 승인 요청 시작 시각 오름차순, 같은 시각이면 결제 아이디 오름차순. 수동 검토(MANUAL_REVIEW) 포함")
    List<Candidate> candidates,

    @Schema(description = "반환 상한을 넘는 후보가 더 있는지")
    boolean truncated
) {

    public record Candidate(

        @Schema(description = "결제 시도 아이디", example = "4611686018427387904")
        String paymentId,

        @Schema(description = "마지막 승인 요청 시작 시각 (UTC, 마이크로초). UNKNOWN 진입 시각이 아니다")
        Instant approvalStartedAt,

        @Schema(description = "결과 미확정 사유 코드", allowableValues = {
            "TIMEOUT", "SERVER_ERROR", "ALREADY_PROCESSED", "CONTRACT", "APPROVAL_MISMATCH", "STALE_IN_PROGRESS", "MANUAL_REVIEW"})
        String unknownReason
    ) {
    }
}
