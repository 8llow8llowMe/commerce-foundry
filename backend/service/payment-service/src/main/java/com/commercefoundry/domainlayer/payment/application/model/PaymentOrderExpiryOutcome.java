package com.commercefoundry.domainlayer.payment.application.model;

/** 주문 만료 이벤트를 받은 결제 시도의 처리 결과 ({@code payment-guide.md} §5-1, #892). */
public enum PaymentOrderExpiryOutcome {

    /** 결제키 없는 READY 를 ABORTED({@code ORDER_EXPIRED})로 바꿨다 — 활성 결제 슬롯이 빈다 */
    ABORTED,
    /** 이 주문의 활성 결제 시도가 없다 — 결제 준비 전에 만료됐거나, 이미 종결(FAILED · ABORTED · LATE_APPROVED)됐다 */
    NO_ACTIVE_PAYMENT,
    /**
     * 결제키가 있다 — PG 승인 요청을 보냈을 수 있어 조회 없이 버리지 않는다. 되돌린 READY · IN_PROGRESS · UNKNOWN 은 복구 스윕(§4-2)이 PG 재조회로 확정하고,
     * 승인된 결제는 order 의 거절 회신(§6) · 늦은 승인 경로가 맡는다
     */
    APPROVAL_STARTED
}
