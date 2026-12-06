package com.commercefoundry.domainlayer.fulfillmentevidence.application.exception;

/** 원천 실패를 정상 빈 조회와 구분한다. 원격 메시지·응답·요청 URL은 전달하지 않는다. */
public class FulfillmentEvidenceSourceException extends RuntimeException {

    private final Source source;
    private final Reason reason;

    public FulfillmentEvidenceSourceException(Source source, Reason reason) {
        super("출고 근거 원천 조회 실패 (%s, %s)".formatted(source, reason));
        this.source = source;
        this.reason = reason;
    }

    public Source source() {
        return source;
    }

    public Reason reason() {
        return reason;
    }

    public enum Source {
        ORDER, DELIVERY
    }

    public enum Reason {
        UNAUTHENTICATED, FORBIDDEN, REQUEST_REJECTED, UNAVAILABLE, INVALID_RESPONSE
    }
}
