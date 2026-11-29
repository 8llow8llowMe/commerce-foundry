package com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto;

import com.commercefoundry.shared.commerce.CurrencyCode;

/**
 * payment-service {@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund} 요청 (#693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령").
 * payment-service 의 DTO 를 가져다 쓰지 않는다. 주문 · 금액 · 통화는 접수 때 클레임에 저장한 값이다 — 다시 계산하지 않는다.
 * 운영자 식별 · 사유 · 확정 시각 · 거래키는 싣지 않는다(감사는 order 의 몫).
 *
 * @param orderId 클레임이 속한 주문 아이디 — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
 * @param amount 클레임에 저장한 환불액 (최소 단위)
 * @param currency 환불 통화
 * @param channel 운영자가 신고한 환불 경로 — {@code PG} · {@code OFF_PG} 정확한 문자열이다(그 밖이면 400 {@code PAYMENT_124})
 */
public record PaymentExternalRefundInternalRequest(long orderId, long amount, CurrencyCode currency, String channel) {
}
