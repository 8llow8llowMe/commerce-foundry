package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto;

/**
 * payment {@code SettlementReconcileResponse}(#219 PR1)의 operations 쪽 사본 — 서비스 간 DTO 는 공유하지 않는다. 작업이 쓰는 칸만 받는다(금액 합계 ·
 * 자동 해소 · 유예 · 상태 칸은 받지 않는다 — 응답에 있어도 무시한다). 숫자 칸은 빠짐을 0 과 구분하려고 박싱 타입이다.
 */
public record SettlementReconcileInternalResponse(String soldDate, Long itemCount, Long mismatchCount, Long newMismatchCount) {
}
