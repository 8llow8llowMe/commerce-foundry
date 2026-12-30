package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.annotation.JsonDeserialize;

/** 매출 문장 문의 접수 본문. 문장은 권한 확인 뒤 Facade 가 검증한다 — 형식 오류는 모두 400 {@code OPERATIONS_ASSISTANT_105} 다. JSON 문자열이 아닌 값은 받지 않는다. */
@Schema(description = "운영 비서 매출 문장 문의 접수")
public record AssistantSalesInquirySubmitRequest(
    @Schema(description = "매출 질문 한 문장. 줄바꿈 없이 1 ~ 200자이고 전화번호 · 주소 · 계좌번호를 넣지 않는다", example = "지난달 순매출 알려줘", maxLength = 200,
        requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = AssistantSalesQuestionSubmitRequest.TextOnly.class) String question
) {

    /** 본문이 없으면 빈 질문으로 넘긴다. */
    public static AssistantSalesInquirySubmitCommand toCommand(String requestKey, AssistantSalesInquirySubmitRequest request) {
        return new AssistantSalesInquirySubmitCommand(requestKey, request == null ? null : request.question());
    }

    /** 질문 문장을 로그에 남기지 않는다. */
    @Override
    public String toString() {
        return "AssistantSalesInquirySubmitRequest[]";
    }
}
