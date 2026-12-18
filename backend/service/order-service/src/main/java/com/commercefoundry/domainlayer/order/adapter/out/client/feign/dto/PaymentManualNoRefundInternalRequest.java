package com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto;

import com.commercefoundry.shared.commerce.CurrencyCode;

/**
 * payment-service {@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund} 요청 (#795, {@code manual-no-refund-seal.md}).
 * payment-service 의 DTO 를 가져다 쓰지 않는다 — 칸 이름은 payment {@code PaymentManualNoRefundRequest} 와 같다. 주문 · 금액 · 통화는 접수 때 클레임에 저장한 값이다.
 * payment 는 같은 클레임의 재호출을 최초 근거(행위자 · 출처 · 메모)와 정확히 대조하므로 메모는 다듬지 않고(trim · 정규화 없이) 그대로 싣는다.
 *
 * <p><b>{@link #toString()} 에 {@code actorId} · {@code memo} 를 싣지 않는다</b> — 공개 저장소 · 운영 로그에 운영자 식별과 메모 원문을 남기지 않는다.
 *
 * @param orderId 클레임이 속한 주문 아이디 — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
 * @param amount 클레임에 저장한 환불액 (최소 단위)
 * @param currency 환불 통화
 * @param actorId 인증 · {@code SETTLEMENT_MANAGE} 인가를 마친 관리자 아이디 (JWT)
 * @param source 무환불 확인 출처 — {@code PG_CONSOLE} 정확한 문자열이다(그 밖이면 400 {@code PAYMENT_129})
 * @param memo 운영자 확인 메모 원문 — 최대 200자, 제어 · 서식 문자 없음(payment 가 400 {@code PAYMENT_130} 으로 검증한다)
 */
public record PaymentManualNoRefundInternalRequest(long orderId, long amount, CurrencyCode currency, long actorId, String source, String memo) {

    @Override
    public String toString() {
        return "PaymentManualNoRefundInternalRequest[orderId=%s, amount=%s, currency=%s, source=%s]".formatted(orderId, amount, currency, source);
    }
}
