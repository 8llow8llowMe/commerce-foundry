package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 대조 불가 결제(가상계좌 · KRW 외 · 결제키 없음)의 결제사 밖 환불을 운영자 근거로 확정 (#879, {@code order-flow-guide.md} §5). payment 는 근거 테이블 DDL
 * ({@code payment-unreconciled-refund-evidence.sql})이 있어야 기록할 수 있으므로 기본은 꺼짐이고,
 * <b>payment 근거 DDL 확인 → payment 배포 → order 배포(꺼짐) → FE 배포 → 켜기</b> 순서다({@code deploy-guide.md}).
 *
 * @param enabled 꺼져 있으면 수동 환불 확정이 받은 근거(환불일 · 이체 확인번호)를 payment 에 싣지 않는다 — 오류가 아니라 지금과 같은 요청이고, 대조 불가 결제는
 *     409 {@code ORDER_062} 그대로다. 켠 뒤 다시 꺼도 이미 기록된 환불은 근거 없는 재요청으로 확정이 끝난다
 */
@ConfigurationProperties("order.claim.unreconciled-refund")
public record ClaimUnreconciledRefundProperties(@DefaultValue("false") boolean enabled) {
}
