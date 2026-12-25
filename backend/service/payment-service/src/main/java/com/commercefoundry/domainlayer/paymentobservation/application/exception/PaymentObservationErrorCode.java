package com.commercefoundry.domainlayer.paymentobservation.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 결제 관측 internal API 의 오류 코드. 바인딩 형식 오류 · 필수 파라미터 누락은 서비스 공용 {@code PAYMENT_198} · {@code PAYMENT_199} 를 쓴다
 * ({@code coding-conventions.md} §8-2).
 */
@Getter
@RequiredArgsConstructor
public enum PaymentObservationErrorCode {
    OBSERVATION_UNAVAILABLE("PAYMENT_OBSERVATION_001", "결제 이상 후보 현황을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 결과 미확정 후보 조회(#224)의 범위 · 상한 오류 — 1970-01-01Z ≤ 시작 < 컷오프 ≤ 현재 시각, 마이크로초, 최대 366일, 상한 1~50. */
    UNKNOWN_CANDIDATE_QUERY_INVALID("PAYMENT_OBSERVATION_101",
        "결과 미확정 후보 조회는 1970-01-01 이후 마이크로초 정밀도의 지난 기간으로 최대 366일, 반환 상한은 1~50이어야 합니다.", HttpStatus.BAD_REQUEST),
    /** 결제 승인 결과 집계(#224)의 범위 오류 — 1970-01-01Z ≤ 시작 < 컷오프 ≤ 현재 시각, 마이크로초, 최대 24시간. */
    APPROVAL_OUTCOME_QUERY_INVALID("PAYMENT_OBSERVATION_102",
        "결제 승인 결과 집계는 1970-01-01 이후 마이크로초 정밀도의 지난 기간으로 최대 24시간이어야 합니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
