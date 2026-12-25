package com.commercefoundry.domainlayer.operationsassistant.application.exception;

/**
 * 결제 승인 결과 집계 원천(payment {@code approval-outcomes}) 조회 실패 (#224). 정상 빈 결과와 구분한다 — 실패를 "실패 0건" 으로 보지 않는다.
 * 원격 메시지 · 응답 본문 · 요청 URL · 원인 예외는 싣지 않는다 — 스캔은 고정 사유({@code SOURCE_UNAVAILABLE})와 아래 사유 코드만 남긴다.
 * HTTP 로 나가지 않는다.
 */
public class PaymentApprovalOutcomeSourceException extends RuntimeException {

    private final Reason reason;

    public PaymentApprovalOutcomeSourceException(Reason reason) {
        super("결제 승인 결과 집계 원천 조회 실패 (%s)".formatted(reason));
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        UNAUTHENTICATED, FORBIDDEN, REQUEST_REJECTED, UNAVAILABLE, INVALID_RESPONSE
    }
}
