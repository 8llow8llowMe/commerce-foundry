package com.commercefoundry.domainlayer.aiusage.application.exception;

/**
 * AI 사용량 원장 internal API(#222 A1) 요청의 필드별 검증 코드 ({@code coding-conventions.md} §8-2). 예약 101~109, 정산 111~119.
 * 메시지에 받은 값을 싣지 않는다.
 */
public final class AiUsageValidationMessage {

    public static final String FEATURE = "AI_USAGE_101:기능 이름은 영문 소문자 · 숫자 · 하이픈으로 된 63자 이하여야 합니다.";
    public static final String PROMPT_VERSION = "AI_USAGE_102:프롬프트 버전은 양수여야 합니다.";
    public static final String CALLER_REF = "AI_USAGE_103:호출 참조는 '소문자 접두어:토막' 형식의 100자 이하여야 합니다.";
    public static final String REQUESTED_MODEL = "AI_USAGE_104:요청 모델 ID 는 영문 · 숫자 · '._:/-' 로 된 64자 이하여야 합니다.";
    public static final String MAX_TOKENS = "AI_USAGE_105:최대 출력 토큰은 1 이상 1,000,000 이하여야 합니다.";
    public static final String INPUT_CHARS = "AI_USAGE_106:입력 글자 수는 0 이상 10,000,000 이하여야 합니다.";
    public static final String IMAGE_COUNT = "AI_USAGE_107:이미지 장수는 0 이상 100 이하여야 합니다.";
    public static final String STRUCTURED = "AI_USAGE_108:구조화 출력 여부가 필요합니다.";
    public static final String PROVIDER = "AI_USAGE_109:Provider 는 anthropic 또는 openai 여야 합니다.";

    public static final String CALL_ID = "AI_USAGE_111:원장 호출 아이디는 양수여야 합니다.";
    public static final String STATUS = "AI_USAGE_112:결과는 COMPLETED · UNUSABLE · FAILED · TIMEOUT · NOT_SENT 중 하나여야 합니다.";
    public static final String TOKENS = "AI_USAGE_113:토큰 수는 0 이상 1,000,000,000 이하여야 하고, COMPLETED · UNUSABLE 이면 네 가지가 모두 있어야 합니다.";
    public static final String MODEL = "AI_USAGE_114:답한 모델 ID 는 영문 · 숫자 · '._:/-' 로 된 64자 이하여야 합니다.";
    public static final String REASON = "AI_USAGE_115:실패 원인은 영문 대문자 · 숫자 · 밑줄로 된 32자 이하여야 합니다.";
    public static final String STATUS_CODE = "AI_USAGE_116:응답 상태 코드는 100 이상 599 이하여야 합니다.";
    public static final String MESSAGE_ID = "AI_USAGE_117:메시지 ID 는 영문 · 숫자 · '_-' 로 된 64자 이하여야 합니다.";
    public static final String ELAPSED_MS = "AI_USAGE_118:걸린 시간은 0 이상이어야 합니다.";

    private AiUsageValidationMessage() {
    }
}
