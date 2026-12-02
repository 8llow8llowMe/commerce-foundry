package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageInternalReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.command.AiUsageReserveCommand;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 원장 예약 요청 (#222 A1) — ai-core {@code AiCallContext} 의 계량 칸을 그대로 옮긴다. 원문(프롬프트 · 이미지)은 없고 길이 · 개수만 있다.
 * 형식 검사는 ai-core 요청 규칙({@code AiRequest.FEATURE_NAME} · {@code CALLER_REF})과 같다 — 원장 행 · 로그에 자유 문자열이 들어가지 않게.
 * 숫자 상한은 예상 비용 계산이 넘치지 않게 넉넉히 둔다.
 */
public record AiUsageReserveRequest(

    @Schema(description = "기능 이름 (ai-core AiRequest.feature, 영문 소문자 · 숫자 · 하이픈 63자 이하)", example = "support-chat")
    @NotBlank(message = AiUsageValidationMessage.FEATURE)
    @Pattern(regexp = "[a-z0-9][a-z0-9-]{0,62}", message = AiUsageValidationMessage.FEATURE)
    String feature,

    @Schema(description = "프롬프트 템플릿 버전. 템플릿 없이 만든 요청이면 null", example = "1")
    @Positive(message = AiUsageValidationMessage.PROMPT_VERSION)
    Integer promptVersion,

    @Schema(description = "호출한 업무의 내부 식별자 ('소문자 접두어:토막', 100자 이하). 주문번호 · 연락처 · 이메일 · 이름은 넣지 않는다. 없으면 null",
        example = "conversation:4611686018427387904")
    @Size(max = 100, message = AiUsageValidationMessage.CALLER_REF)
    @Pattern(regexp = "[a-z][a-z0-9-]{0,30}(?::[A-Za-z0-9_-]{1,64}){1,3}", message = AiUsageValidationMessage.CALLER_REF)
    String callerRef,

    @Schema(description = "요청한 모델 ID — 예상 비용의 단가", example = "claude-opus-5-5")
    @NotBlank(message = AiUsageValidationMessage.REQUESTED_MODEL)
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._:/-]{0,63}", message = AiUsageValidationMessage.REQUESTED_MODEL)
    String requestedModel,

    @Schema(description = "최대 출력 토큰 — 예상 비용의 출력 몫", example = "1024")
    @NotNull(message = AiUsageValidationMessage.MAX_TOKENS)
    @Positive(message = AiUsageValidationMessage.MAX_TOKENS)
    @Max(value = 1_000_000, message = AiUsageValidationMessage.MAX_TOKENS)
    Integer maxTokens,

    @Schema(description = "마스킹 뒤 입력 글자 수 — 예상 비용의 입력 몫", example = "2400")
    @NotNull(message = AiUsageValidationMessage.INPUT_CHARS)
    @PositiveOrZero(message = AiUsageValidationMessage.INPUT_CHARS)
    @Max(value = 10_000_000, message = AiUsageValidationMessage.INPUT_CHARS)
    Long inputChars,

    @Schema(description = "이미지 장수", example = "0")
    @NotNull(message = AiUsageValidationMessage.IMAGE_COUNT)
    @PositiveOrZero(message = AiUsageValidationMessage.IMAGE_COUNT)
    @Max(value = 100, message = AiUsageValidationMessage.IMAGE_COUNT)
    Integer imageCount,

    @Schema(description = "구조화 출력 호출이면 true", example = "false")
    @NotNull(message = AiUsageValidationMessage.STRUCTURED)
    Boolean structured,

    @Schema(description = "예약 때 고른 Provider", allowableValues = {"anthropic", "openai"}, example = "anthropic")
    @NotNull(message = AiUsageValidationMessage.PROVIDER)
    @Pattern(regexp = "anthropic|openai", message = AiUsageValidationMessage.PROVIDER)
    String provider
) {

    /** @param callerService 검증된 서비스 토큰의 호출 서비스 ID */
    public AiUsageInternalReserveCommand toCommand(String callerService) {
        return new AiUsageInternalReserveCommand(callerService, new AiUsageReserveCommand(
            feature, promptVersion, callerRef, requestedModel, maxTokens, inputChars, imageCount, structured, provider
        ));
    }
}
