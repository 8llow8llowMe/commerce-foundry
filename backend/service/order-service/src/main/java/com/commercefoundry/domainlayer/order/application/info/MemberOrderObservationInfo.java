package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;

/**
 * 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2, {@code member-withdrawal-evidence.md}). 한 DB 읽기 스냅숏의 사실만 담는다 — 탈퇴 허가 · 거절 판정은 없다.
 * 주문 · 클레임 아이디, 금액, 고객 정보, 실패 코드 원문은 담지 않는다.
 *
 * @param observedAt 관측 기준 시각 (UTC, 마이크로초). 스냅숏은 이 시각 이후에 잡힌다
 * @param orderStatusCounts {@link OrderStatus} 전 값을 enum 순서로, 0 건 포함
 * @param claimStatusCounts 0 건이 아닌 (유형, 상태, 환불 실패 분류) 조합만, 유형 · 상태 · 분류 enum 순서
 */
public record MemberOrderObservationInfo(Instant observedAt, List<OrderStatusCount> orderStatusCounts, List<ClaimStatusCount> claimStatusCounts) {

    public MemberOrderObservationInfo {
        orderStatusCounts = List.copyOf(orderStatusCounts);
        claimStatusCounts = List.copyOf(claimStatusCounts);
    }

    public record OrderStatusCount(OrderStatus status, long count) {
    }

    /** {@code refundFailure} 는 상태가 {@link Claim.Status#REFUND_FAILED} 일 때만 값이 있고 그 밖에는 null 이다. */
    public record ClaimStatusCount(Claim.Type type, Claim.Status status, RefundFailure refundFailure, long count) {
    }

    /** 환불 실패(REFUND_FAILED) 클레임의 분류 — 저장된 실패 코드 원문 대신 내보낸다. */
    public enum RefundFailure {
        /** 결과 미확인 — 재시도 상한을 넘어 미확정으로 닫혔다({@link Claim#REFUND_UNCONFIRMED}). */
        UNCONFIRMED,
        /** 다른 환불에 막혔을 수 있다({@link Claim#REFUND_BLOCKED_CODE}, {@link Claim#isRefundWaiting()} 과 같은 판정). */
        WAITING,
        /** 그 밖의 실패 코드 — 결제사 종결 거절({@link Claim#isRefundRejected()}, {@link Claim.RefundFailureKind#REJECTED}). */
        OTHER
    }
}
