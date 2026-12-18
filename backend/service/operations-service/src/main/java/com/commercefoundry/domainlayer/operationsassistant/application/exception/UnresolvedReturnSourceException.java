package com.commercefoundry.domainlayer.operationsassistant.application.exception;

/**
 * 미처리 반품 원천(order {@code unresolved-return-review-candidates}) 조회 실패 (#224 P2). 정상 빈 쪽과 구분한다.
 * 원격 메시지 · 응답 본문 · 요청 URL · 원인 예외는 싣지 않는다 — 스캔은 고정 사유({@code SOURCE_UNAVAILABLE})만 남긴다. HTTP 로 나가지 않는다.
 */
public class UnresolvedReturnSourceException extends RuntimeException {

    private final Reason reason;

    public UnresolvedReturnSourceException(Reason reason) {
        super("미처리 반품 원천 조회 실패 (%s)".formatted(reason));
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        UNAUTHENTICATED, FORBIDDEN, REQUEST_REJECTED, UNAVAILABLE, INVALID_RESPONSE
    }
}
