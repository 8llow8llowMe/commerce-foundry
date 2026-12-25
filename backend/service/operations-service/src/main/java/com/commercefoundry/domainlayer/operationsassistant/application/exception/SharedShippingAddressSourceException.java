package com.commercefoundry.domainlayer.operationsassistant.application.exception;

/**
 * 같은 배송지 묶음 원천(order {@code shared-shipping-address-groups}) 조회 실패 (#224). 정상 빈 쪽과 구분한다.
 * 원격 메시지 · 응답 본문 · 요청 URL · 원인 예외 · 대표 주문 아이디는 싣지 않는다 — 스캔은 고정 사유({@code SOURCE_UNAVAILABLE})와 아래 사유 코드만 남긴다.
 * HTTP 로 나가지 않는다.
 */
public class SharedShippingAddressSourceException extends RuntimeException {

    private final Reason reason;

    public SharedShippingAddressSourceException(Reason reason) {
        super("같은 배송지 묶음 원천 조회 실패 (%s)".formatted(reason));
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        UNAUTHENTICATED, FORBIDDEN, REQUEST_REJECTED, UNAVAILABLE, INVALID_RESPONSE
    }
}
