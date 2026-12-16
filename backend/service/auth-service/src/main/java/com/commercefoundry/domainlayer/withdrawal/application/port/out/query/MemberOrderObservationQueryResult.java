package com.commercefoundry.domainlayer.withdrawal.application.port.out.query;

import java.time.Instant;
import java.util.List;

/**
 * order-service 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2 계약). 상태 문자열은 원문 그대로 담는다 — 아는 값인지 · 막는 값인지는 Processor 가 판정한다.
 * 어댑터는 계약(완결 목록 · 음수 없음 · 공백 없음 등)을 지킨 응답만 이 결과로 바꾼다.
 *
 * @param observedAt order 가 관측한 시각. 판정에는 쓰지 않는다
 * @param orderStatusCounts 주문 상태별 주문 수 — auth 가 아는 모든 주문 상태가 한 번씩 있다(0 건 포함). 모르는 상태가 더 있을 수 있다
 * @param claimStatusCounts 클레임 유형 · 상태 · 환불 실패 분류별 클레임 수(1 이상). 클레임이 없으면 비어 있다
 */
public record MemberOrderObservationQueryResult(Instant observedAt, List<OrderStatusCount> orderStatusCounts, List<ClaimStatusCount> claimStatusCounts) {

    public MemberOrderObservationQueryResult {
        orderStatusCounts = List.copyOf(orderStatusCounts);
        claimStatusCounts = List.copyOf(claimStatusCounts);
    }

    /** 주문 상태 하나의 주문 수(0 이상). */
    public record OrderStatusCount(String status, long count) {
    }

    /** 클레임 유형 · 상태 · 환불 실패 분류 하나의 클레임 수(1 이상). {@code refundFailure} 는 없을 수 있다(null). */
    public record ClaimStatusCount(String type, String status, String refundFailure, long count) {
    }
}
