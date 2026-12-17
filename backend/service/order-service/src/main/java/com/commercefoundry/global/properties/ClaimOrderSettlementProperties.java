package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 정리 불가 취소 · 반품의 어드민 주문 정리 (#695 PR-2 · 반품 PR-4, {@code order-flow-guide.md} §5 "주문 정리" · "반품 주문 정리"). 결정 이력의 새 종류
 * ({@code ORDER_SETTLEMENT})는 check 제약을 바꾸는 운영 DDL({@code ddl/claim-decision-order-settlement.sql})이 먼저 적용돼야 저장되므로 기본은 꺼짐이고,
 * <b>DDL 적용 → 배포 → 켜기</b> 순서다. 반품은 추가 DDL 없이 같은 값으로 열린다 — 이미 켜진 환경은 PR-4 배포로 반품 정리가 열린다.
 *
 * @param enabled 꺼져 있으면 실행은 503 {@code ORDER_077}, 미리보기는 막힌 이유 {@code FEATURE_OFF} 다
 */
@ConfigurationProperties("order.claim.order-settlement")
public record ClaimOrderSettlementProperties(@DefaultValue("false") boolean enabled) {
}
