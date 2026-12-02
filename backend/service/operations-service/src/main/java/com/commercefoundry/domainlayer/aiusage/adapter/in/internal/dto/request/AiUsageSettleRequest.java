package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageSettleCommand;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageValidationMessage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * 원장 정산 요청 (#222 A1) — ai-core {@code AiCallOutcome} · {@code AiUsage} 의 칸 이름을 그대로 쓴다. 원문(응답 본문) · 예외 메시지는 없다.
 * 실패 원인 · 모델 · 메시지 ID 는 형식을 좁혀 원장 행에 자유 문자열이 들어가지 않게 한다.
 */
public record AiUsageSettleRequest(

    @Schema(description = "호출 결과", allowableValues = {"COMPLETED", "UNUSABLE", "FAILED", "TIMEOUT", "NOT_SENT"}, example = "COMPLETED")
    @NotNull(message = AiUsageValidationMessage.STATUS)
    @Pattern(regexp = "COMPLETED|UNUSABLE|FAILED|TIMEOUT|NOT_SENT", message = AiUsageValidationMessage.STATUS)
    String status,

    @Schema(description = "캐시를 거치지 않은 입력 토큰. COMPLETED · UNUSABLE 이면 필수, 나머지는 무시한다", example = "1200")
    @PositiveOrZero(message = AiUsageValidationMessage.TOKENS)
    @Max(value = 1_000_000_000L, message = AiUsageValidationMessage.TOKENS)
    Long inputTokens,

    @Schema(description = "출력 토큰. COMPLETED · UNUSABLE 이면 필수", example = "300")
    @PositiveOrZero(message = AiUsageValidationMessage.TOKENS)
    @Max(value = 1_000_000_000L, message = AiUsageValidationMessage.TOKENS)
    Long outputTokens,

    @Schema(description = "캐시에 새로 쓴 입력 토큰(없으면 0). COMPLETED · UNUSABLE 이면 필수", example = "0")
    @PositiveOrZero(message = AiUsageValidationMessage.TOKENS)
    @Max(value = 1_000_000_000L, message = AiUsageValidationMessage.TOKENS)
    Long cacheCreationInputTokens,

    @Schema(description = "캐시에서 읽은 입력 토큰(없으면 0). COMPLETED · UNUSABLE 이면 필수", example = "0")
    @PositiveOrZero(message = AiUsageValidationMessage.TOKENS)
    @Max(value = 1_000_000_000L, message = AiUsageValidationMessage.TOKENS)
    Long cacheReadInputTokens,

    @Schema(description = "답한 모델 ID. 없으면 null(요청한 모델 단가로 계산한다)", example = "claude-opus-5-5")
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._:/-]{0,63}", message = AiUsageValidationMessage.MODEL)
    String model,

    @Schema(description = "실패 원인 이름(ai-core AiException.Reason). 없으면 null", example = "UNAVAILABLE")
    @Pattern(regexp = "[A-Z][A-Z0-9_]{0,31}", message = AiUsageValidationMessage.REASON)
    String reason,

    @Schema(description = "API 오류 응답의 HTTP 상태 코드. 없으면 null", example = "529")
    @Min(value = 100, message = AiUsageValidationMessage.STATUS_CODE)
    @Max(value = 599, message = AiUsageValidationMessage.STATUS_CODE)
    Integer statusCode,

    @Schema(description = "API 메시지 ID. 없으면 null", example = "msg_01AbCdEf")
    @Pattern(regexp = "[A-Za-z0-9_-]{1,64}", message = AiUsageValidationMessage.MESSAGE_ID)
    String messageId,

    @Schema(description = "걸린 시간(ms)", example = "5300")
    @NotNull(message = AiUsageValidationMessage.ELAPSED_MS)
    @PositiveOrZero(message = AiUsageValidationMessage.ELAPSED_MS)
    Long elapsedMs
) {

    /** 응답을 받은 결과(COMPLETED · UNUSABLE)는 실측 비용을 매기므로 토큰 네 가지가 모두 있어야 한다. 결과 값이 틀리면 {@code status} 검증이 먼저 막는다. */
    @Schema(hidden = true)
    @AssertTrue(message = AiUsageValidationMessage.TOKENS)
    public boolean isUsagePresentWhenCharged() {
        if (!"COMPLETED".equals(status) && !"UNUSABLE".equals(status)) {
            return true;
        }
        return inputTokens != null && outputTokens != null && cacheCreationInputTokens != null && cacheReadInputTokens != null;
    }

    /** 토큰이 네 가지 다 있으면 사용량으로 싣는다 — 응답을 받지 못한 결과에서는 정산이 무시한다. */
    public AiUsageSettleCommand toCommand(long callId) {
        boolean hasUsage = inputTokens != null && outputTokens != null && cacheCreationInputTokens != null && cacheReadInputTokens != null;
        AiTokenUsage usage = hasUsage ? new AiTokenUsage(inputTokens, outputTokens, cacheCreationInputTokens, cacheReadInputTokens) : null;
        return new AiUsageSettleCommand(callId, AiUsageStatus.valueOf(status), usage, model, reason, statusCode, messageId, elapsedMs);
    }
}
