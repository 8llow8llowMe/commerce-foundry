package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.annotation.JsonDeserialize;

/** 탐지 결과 설명 접수 본문. 종류는 권한 확인 뒤 Facade 가 검증한다 — 형식 오류는 모두 400 {@code ASSISTANT_FINDING_103} 이다. JSON 문자열이 아닌 값은 받지 않는다. */
@Schema(description = "운영 비서 탐지 결과 설명 접수")
public record AssistantFindingExplanationSubmitRequest(
    @Schema(description = "설명할 탐지 종류 코드. 탐지 결과 목록에 보이는 종류만 받는다", example = "OVERDUE_FULFILLMENT", maxLength = 48,
        requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = AssistantSalesQuestionSubmitRequest.TextOnly.class) String type
) {

    /** 본문이 없으면 빈 종류로 넘긴다. */
    public static AssistantFindingExplanationSubmitCommand toCommand(String requestKey, AssistantFindingExplanationSubmitRequest request) {
        return new AssistantFindingExplanationSubmitCommand(requestKey, request == null ? null : request.type());
    }
}
