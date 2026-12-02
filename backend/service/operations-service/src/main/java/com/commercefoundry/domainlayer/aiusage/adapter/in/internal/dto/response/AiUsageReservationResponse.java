package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record AiUsageReservationResponse(

    @Schema(description = "원장 호출 아이디 — 정산 경로에 그대로 쓴다", example = "4611686018427387904")
    String callId
) {
}
