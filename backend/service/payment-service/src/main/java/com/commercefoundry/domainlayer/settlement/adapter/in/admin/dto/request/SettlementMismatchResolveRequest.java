package com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 어드민 정산 불일치 직접 해소 요청 (#219 PR3b). 사유는 앞뒤 공백(전각 공백 포함)을 <b>검증 전에</b> 뺀다 — 뺀 뒤 1~500자가 규칙이라서 compact 생성자에서 자른다
 * (JSON 역직렬화도 이 생성자를 거친다). 공백만이면 {@code @NotBlank}(Character#isWhitespace 기준)가 비었다고 본다.
 * 사유는 자유 입력이라 주문번호 · 개인정보가 섞일 수 있어 {@link #toString()} 에 싣지 않는다.
 */
@Schema(description = "어드민 정산 불일치 직접 해소 요청")
public record SettlementMismatchResolveRequest(

    @Schema(description = "해소 사유 — 무엇을 확인하고 닫는지 (앞뒤 공백을 뺀 뒤 1~500자, 줄바꿈 · 탭 불가). 고객 개인정보 · 주문번호 · 계좌번호를 적지 않는다",
        example = "PG 정산서에서 승인 금액을 직접 확인함")
    @NotBlank(message = SettlementValidationMessage.RESOLVE_REASON_REQUIRED)
    @Size(max = 500, message = SettlementValidationMessage.RESOLVE_REASON_LENGTH_MAX)
    @Pattern(regexp = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*", message = SettlementValidationMessage.RESOLVE_REASON_INVALID_CHARACTER)
    String reason
) {

    public SettlementMismatchResolveRequest {
        reason = reason == null ? null : reason.strip();
    }

    /** 사유 원문을 로그에 남기지 않는다. */
    @Override
    public String toString() {
        return "SettlementMismatchResolveRequest[reasonLength=" + (reason == null ? 0 : reason.length()) + "]";
    }
}
