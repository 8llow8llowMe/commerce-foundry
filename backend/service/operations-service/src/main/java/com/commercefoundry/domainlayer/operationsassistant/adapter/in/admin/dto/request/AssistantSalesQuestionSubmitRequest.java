package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesQuestionSubmitCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * 운영 비서 순매출 질문 접수 본문. 자연어 해석 전 단계라 정해진 집계 입력만 받는다.
 * 칸은 문자열로 받아 권한 확인 뒤 Facade 가 검증한다 — 형식 오류는 모두 400 {@code OPERATIONS_ASSISTANT_102} 다.
 * JSON 문자열이 아닌 값(숫자 · 불리언 · 배열 · 객체)은 문자열로 바꾸지 않고 본문 해석 오류로 끊는다 — 큰 ID 를 숫자로 보내 정밀도를 잃는 클라이언트를 받아 주지 않는다.
 */
@Schema(description = "운영 비서 순매출 질문 접수")
public record AssistantSalesQuestionSubmitRequest(
    @Schema(description = "기간 단위", allowableValues = {"DAILY", "WEEKLY", "MONTHLY"}, example = "DAILY", requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = TextOnly.class) String periodType,

    @Schema(description = "기간에 속한 매장 시간대 날짜 (yyyy-MM-dd). 없으면 가장 최근에 끝난 기간", example = "2026-11-30", nullable = true)
    @JsonDeserialize(using = TextOnly.class) String date,

    @Schema(description = "통화", allowableValues = {"KRW", "USD"}, example = "KRW", requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = TextOnly.class) String currency,

    @Schema(description = "근거로 삼을 매출 리포트 작업 아이디 (양의 십진수 문자열)", example = "9250000000000002", requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonDeserialize(using = TextOnly.class) String sourceSalesReportJobId
) {

    /** JSON 문자열 토큰만 받는다. null 은 이 deserializer 를 거치지 않고 null 이다. */
    public static final class TextOnly extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw new IllegalArgumentException("Text token required");
            }
            return parser.getString();
        }
    }

    /** 본문이 없으면 모든 칸이 빈 입력으로 넘긴다. */
    public static AssistantSalesQuestionSubmitCommand toCommand(String requestKey, AssistantSalesQuestionSubmitRequest request) {
        if (request == null) {
            return new AssistantSalesQuestionSubmitCommand(requestKey, null, null, null, null);
        }
        return new AssistantSalesQuestionSubmitCommand(requestKey, request.periodType(), request.date(), request.currency(), request.sourceSalesReportJobId());
    }
}
