package com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * payment-service {@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund} 요청 (#693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령").
 * payment-service 의 DTO 를 가져다 쓰지 않는다. 주문 · 금액 · 통화는 접수 때 클레임에 저장한 값이다 — 다시 계산하지 않는다.
 *
 * <p>뒤 네 칸은 대조 불가 결제의 결제사 밖 환불 근거다 (#879) — 전부 있거나 전부 null 이고, <b>null 칸은 본문에 쓰지 않아 근거 없는 요청은 이 칸이 생기기 전과 같다</b>.
 * {@link #toString()} 에 근거 값을 싣지 않는다.
 *
 * @param orderId 클레임이 속한 주문 아이디 — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
 * @param amount 클레임에 저장한 환불액 (최소 단위)
 * @param currency 환불 통화
 * @param channel 운영자가 신고한 환불 경로 — {@code PG} · {@code OFF_PG} 정확한 문자열이다(그 밖이면 400 {@code PAYMENT_124})
 * @param actorId 인증 · {@code SETTLEMENT_MANAGE} 인가를 마친 관리자 아이디 (JWT, 400 {@code PAYMENT_132})
 * @param reason 처리 사유 원문 — 다듬지 않는다 (400 {@code PAYMENT_133})
 * @param refundedOn 환불일 {@code YYYY-MM-DD} (400 {@code PAYMENT_134})
 * @param transferReference 이체 확인번호 (400 {@code PAYMENT_135})
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentExternalRefundInternalRequest(
    long orderId, long amount, CurrencyCode currency, String channel, Long actorId, String reason, String refundedOn, String transferReference
) {

    @Override
    public String toString() {
        return "PaymentExternalRefundInternalRequest[orderId=%s, amount=%s, currency=%s, channel=%s, evidence=%s]".formatted(orderId, amount, currency, channel,
            actorId == null ? "absent" : "present");
    }
}
