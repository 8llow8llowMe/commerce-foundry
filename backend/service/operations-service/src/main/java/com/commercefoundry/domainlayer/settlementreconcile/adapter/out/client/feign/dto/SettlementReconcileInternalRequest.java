package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto;

/**
 * payment {@code SettlementReconcileRequest}(#219 PR1)의 operations 쪽 사본 — 서비스 간 DTO 는 공유하지 않는다.
 *
 * @param soldDate PG 매출일 {@code yyyy-MM-dd} (KST). 날짜 타입 직렬화 설정에 기대지 않고 ISO 문자열로 보낸다
 */
public record SettlementReconcileInternalRequest(String soldDate) {
}
