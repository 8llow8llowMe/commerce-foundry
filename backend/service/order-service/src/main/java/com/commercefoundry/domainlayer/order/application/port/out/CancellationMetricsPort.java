package com.commercefoundry.domainlayer.order.application.port.out;

/**
 * 결제 후 취소 관측 지표 (#684 PR-4 머지 조건 ②, {@code order-flow-guide.md} §1-4 "알려진 한계"). 구현은 {@code adapter/out/observation} 의 Micrometer 어댑터다.
 * 지표 실패는 호출자에게 던지지 않는다 — 환불 · 정리 결과를 바꾸지 않는다.
 */
public interface CancellationMetricsPort {

    /**
     * 환불은 확정됐는데 주문을 정리하지 못해 클레임을 {@code RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)} 로 닫았다 — 주문이 취소 요청에 갇혀 출고가 보류된다.
     * 운영자 수습(#695) 대상이라 0 이 아니면 경보한다.
     *
     * @param partial 고객 멱등 키로 접수한 부분 취소인가 — 아니면 결정적 키의 전체 취소(남은 수량 전부)다
     */
    void recordUnsettledCancellation(boolean partial);
}
