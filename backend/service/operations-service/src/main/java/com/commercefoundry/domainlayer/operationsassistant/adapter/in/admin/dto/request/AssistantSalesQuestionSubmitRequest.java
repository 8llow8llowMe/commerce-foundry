package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesQuestionSubmitCommand;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 운영 비서 순매출 질문 접수 본문. 자연어 해석 전 단계라 정해진 집계 입력만 받는다.
 * 칸은 문자열로 받아 권한 확인 뒤 Facade 가 검증한다 — 형식 오류는 모두 400 {@code OPERATIONS_ASSISTANT_102} 다.
 */
@Schema(description = "운영 비서 순매출 질문 접수")
public record AssistantSalesQuestionSubmitRequest(
    @Schema(description = "기간 단위", allowableValues = {"DAILY", "WEEKLY", "MONTHLY"}, example = "DAILY", requiredMode = Schema.RequiredMode.REQUIRED)
    String periodType,

    @Schema(description = "기간에 속한 매장 시간대 날짜 (yyyy-MM-dd). 없으면 가장 최근에 끝난 기간", example = "2026-11-30", nullable = true)
    String date,

    @Schema(description = "통화", allowableValues = {"KRW", "USD"}, example = "KRW", requiredMode = Schema.RequiredMode.REQUIRED)
    String currency,

    @Schema(description = "근거로 삼을 매출 리포트 작업 아이디 (양의 십진수 문자열)", example = "9250000000000002", requiredMode = Schema.RequiredMode.REQUIRED)
    String sourceSalesReportJobId
) {

    /** 본문이 없으면 모든 칸이 빈 입력으로 넘긴다. */
    public static AssistantSalesQuestionSubmitCommand toCommand(String requestKey, AssistantSalesQuestionSubmitRequest request) {
        if (request == null) {
            return new AssistantSalesQuestionSubmitCommand(requestKey, null, null, null, null);
        }
        return new AssistantSalesQuestionSubmitCommand(requestKey, request.periodType(), request.date(), request.currency(), request.sourceSalesReportJobId());
    }
}
