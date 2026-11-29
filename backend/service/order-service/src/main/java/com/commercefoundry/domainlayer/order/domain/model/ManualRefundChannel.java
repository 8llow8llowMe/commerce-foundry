package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 운영자가 신고한 수동 환불 경로 (#693) — 수동 환불 확정 전에 payment 에 외부 확인 환불로 기록할 때 싣고, payment 가 PG 잔액으로 검증한다
 * ({@code payment-guide.md} §8 "외부 확인 환불 기록 명령"). payment 가 답한 경로가 결제 원장의 정본이다 — 이미 기록된 클레임이면 신고한 경로와 다를 수 있다.
 * domain 에 두는 이유: 수동 환불 확정이라는 클레임 결정의 맥락(#693 PR-2)에서 order 가 쓰는 개념이고, payment 와는 어댑터의 문자열 계약({@code "PG"} · {@code "OFF_PG"})으로만 나뉜다.
 * 어드민 확정 응답의 {@code refundConfirmation.channel} 은 이 값의 metadata 다.
 */
@Getter
@RequiredArgsConstructor
public enum ManualRefundChannel implements CodeNameDescribable {

    /** PG 상점관리자(콘솔)에서 환불했다 — PG 잔액이 줄었어야 한다. */
    PG("결제사 관리자 화면 환불", "결제사(PG) 관리자 화면에서 환불했습니다."),

    /** PG 밖(계좌 송금 등)으로 환불했다 — PG 잔액은 결제 원장 그대로여야 한다. */
    OFF_PG("결제사 밖 환불", "계좌 송금 등 결제사 밖에서 환불했습니다.");

    private final String displayName;
    private final String description;
}
