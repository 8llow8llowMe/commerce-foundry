package com.commercefoundry.domainlayer.member.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;

/** 수신 동의 재확인 대상 조회 (#230 C2) — 회원 아이디 오름차순 커서. */
public record MarketingReconfirmTargetsInternalRequest(

    @Schema(description = "이 회원 아이디 다음부터 — 처음이면 0 또는 생략", example = "0")
    @PositiveOrZero(message = MemberValidationMessage.MARKETING_RECONFIRM_AFTER_ID_MIN)
    Long afterMemberId,

    @Schema(description = "가져올 수 — 1~100, 생략하면 100", example = "100")
    @Min(value = 1, message = MemberValidationMessage.MARKETING_RECONFIRM_SIZE_RANGE)
    @Max(value = 100, message = MemberValidationMessage.MARKETING_RECONFIRM_SIZE_RANGE)
    Integer size
) {

    public long afterMemberIdOrZero() {
        return afterMemberId == null ? 0L : afterMemberId;
    }

    public int sizeOrDefault() {
        return size == null ? 100 : size;
    }
}
