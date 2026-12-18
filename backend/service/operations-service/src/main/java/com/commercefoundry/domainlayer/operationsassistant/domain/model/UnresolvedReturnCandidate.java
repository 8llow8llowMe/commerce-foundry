package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * order 원천이 미처리 반품 검토 후보로 준 반품 한 건 (#224 P2, order {@code unresolved-return-review-candidates}). 판정은 하지 않은 원천 사실이다 —
 * 몇 시간 지나야 미처리인지는 {@code UnresolvedReturnFindingProcessor} 가 정한다. 주문 아이디 · 시도 횟수 · 다음 시도 시각은 판정에 쓰지 않아 담지 않는다.
 *
 * @param claimId 클레임 아이디(양수)
 * @param status 원천 상태(계약의 다섯 값)
 * @param requestedAt 반품 접수 시각(원천 범위 · 정렬 기준, 마이크로초 정밀도)
 * @param approvedAt 승인 시각. 승인 전이면 null
 */
public record UnresolvedReturnCandidate(long claimId, Status status, Instant requestedAt, Instant approvedAt) {

    public UnresolvedReturnCandidate {
        if (claimId <= 0) {
            throw new IllegalArgumentException("claimId");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(requestedAt, "requestedAt");
    }

    /** 원천이 주는 반품 상태 — 그 밖의 값은 계약 위반이다. */
    public enum Status {
        /** 접수 — 운영자 승인 · 거절 대기. */
        REQUESTED,
        /** 승인 — 환불 대기(파이프라인 · 재시도 스케줄러가 잇는다). */
        APPROVED,
        /** 환불 확정 — 재고 복원 대기. */
        REFUNDED,
        /** 환불 종결 실패 — 운영자 확인이 필요하다. */
        REFUND_FAILED,
        /** 재고 복원(또는 주문 정리) 종결 실패 — 운영자 확인이 필요하다. */
        RESTORATION_FAILED
    }
}
