package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "회원 탈퇴 결과")
public record WithdrawalResponse(

    @Schema(description = "탈퇴 시각 (UTC, ISO-8601)", example = "2026-12-26T03:00:00.123456Z")
    Instant withdrawnAt
) {
}
