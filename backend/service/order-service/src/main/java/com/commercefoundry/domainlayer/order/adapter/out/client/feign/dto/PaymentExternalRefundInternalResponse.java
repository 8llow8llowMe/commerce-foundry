package com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * payment-service 외부 확인 환불 기록 200 응답 (#693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령"). 판정은 오류가 아니라 이 데이터다. 아이디는 문자열이다.
 * 칸 이름은 payment 의 {@code PaymentCancelExternalRefundResponse} 와 같다. 분류에 쓰지 않는 칸({@code paymentStatus} · {@code refundedAmount} · {@code retainedAmount})과
 * 모르는 칸은 무시한다 — 쓰지 않는 칸의 모양이 바뀌어 기록 확정을 읽지 못하는 일이 없게 한다.
 *
 * @param outcome 판정 — {@code RECORDED} · {@code ALREADY_REFUNDED} · {@code UNCONFIRMED}. 정확히 같은 문자열만 인정한다
 * @param reason 판정 이유 코드 — 로그 · {@code PG_UNAVAILABLE} 분류 · 미확정 안내 묶음에만 쓴다
 * @param channel 원장에 기록된 환불 경로 — {@code RECORDED} 에만 있다({@code PG} · {@code OFF_PG}). 이미 기록된 클레임이면 요청이 아니라 기록된 경로다. 그 밖은 null
 * @param pgReconciled 결제사 잔액으로 대조한 기록인가 (#879) — {@code RECORDED} 에만 있다. 이 칸이 없는 이전 payment 의 응답은 null 이다
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentExternalRefundInternalResponse(String paymentId, String claimId, String outcome, String reason, String channel, Boolean pgReconciled) {
}
