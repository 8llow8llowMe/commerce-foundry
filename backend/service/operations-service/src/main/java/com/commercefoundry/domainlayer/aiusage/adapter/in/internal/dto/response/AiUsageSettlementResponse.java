package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record AiUsageSettlementResponse(

    @Schema(description = "이번 요청이 정산을 반영했는지. 이미 닫힌 호출(중복 정산 · 회수가 먼저 닫음 · 보존 정리로 없음)이면 false 이고 아무것도 바꾸지 않았다")
    boolean applied
) {
}
