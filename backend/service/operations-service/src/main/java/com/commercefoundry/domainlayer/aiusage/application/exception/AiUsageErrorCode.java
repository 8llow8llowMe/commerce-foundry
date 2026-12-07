package com.commercefoundry.domainlayer.aiusage.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * AI 사용량 원장 오류 코드 ({@code coding-conventions.md} §8). 진입은 둘이다 — in-process 계량 어댑터({@code AiUsageMeteringInterceptor}, #435)는 ai-core
 * {@code AiException} 으로 번역하고(작업 핸들러가 작업 실패 코드로 남긴다), 원장 internal API(#222 A1, {@code AiUsageInternalController})는 이 상태 코드 · 코드로 답한다.
 *
 * <p>internal 호출자(원격 계량 인터셉터)가 상태 코드만으로 다시 시도할지 가를 수 있게 둔다 — 재시도하지 않는 실패는 400 · 403 · 429,
 * 다시 시도할 수 있는 실패는 409({@link #RESERVE_CONTENDED}) · 503({@link #LEDGER_UNAVAILABLE}) 이다 ({@code bootstrap-conventions.md} AI 원장 internal API).
 */
@Getter
@RequiredArgsConstructor
public enum AiUsageErrorCode {

    /**
     * 월 한도를 넘는 예약이다 — 같은 달에는 다시 시도해도 통과하지 않는다. ai-core {@code BUDGET_EXCEEDED}(재시도 없음)로 번역한다. internal 은 429 이고
     * {@code Retry-After} 를 붙이지 않는다 — 풀리는 시각이 다음 달 1일(또는 한도 상향)이라 재시도 신호가 아니다.
     */
    BUDGET_EXCEEDED("AI_USAGE_001", "이번 달 AI 사용 한도를 넘어 요청하지 않았습니다.", HttpStatus.TOO_MANY_REQUESTS),
    /** internal 예약의 호출 서비스 · 기능 조합이 허용 목록({@code operations.ai.internal.allowed-features})에 없다 — 설정을 바꾸기 전에는 다시 시도해도 같다. */
    FEATURE_NOT_ALLOWED("AI_USAGE_010", "이 서비스에 허용되지 않은 AI 기능입니다.", HttpStatus.FORBIDDEN),
    /**
     * 월 카운터를 두고 다른 예약 · 정산과 엇갈려 정해진 횟수 안에 예약을 판정하지 못했다 — 일시적 DB 경합이다. 계량 어댑터가 ai-core
     * {@code METERING_FAILED}(재시도)로 번역한다. internal 은 409 이고 다시 시도할 수 있다.
     */
    RESERVE_CONTENDED("AI_USAGE_020", "AI 사용량 예약이 다른 요청과 겹쳤습니다. 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /** 접두어 없는 검증 메시지 · 깨진 JSON 의 폴백 (§8-2). 필드별 코드는 {@code AiUsageValidationMessage}. */
    INVALID_REQUEST("AI_USAGE_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    INVALID_DAILY_WINDOW("AI_USAGE_120", "AI 사용량 일별 조회 기간 또는 관측 시각이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 경로 변수 또는 조회 파라미터 형식을 읽을 수 없다. */
    PARAMETER_TYPE_INVALID("AI_USAGE_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("AI_USAGE_199", "필수 요청 파라미터가 누락되었습니다.", HttpStatus.BAD_REQUEST),
    /**
     * 원장을 지금 사용할 수 없다 — DB · 트랜잭션 실패, 월 한도 · 단가 설정 누락. internal 은 503 이고 다시 시도할 수 있다(설정 누락은 설정을 고칠 때까지 같다).
     * in-process 경로는 같은 실패를 ai-core {@code METERING_FAILED} 로 번역한다.
     */
    LEDGER_UNAVAILABLE("AI_USAGE_501", "AI 사용량 원장을 지금 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
