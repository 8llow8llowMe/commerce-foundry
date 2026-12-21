package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * payment 원천이 결과 미확정(UNKNOWN) 후보로 준 결제 한 건 (#224 P3-1 PR-C, payment {@code unknown-candidates}). 판정은 하지 않은 원천 사실이다 —
 * 얼마나 지나야 장기 체류인지는 {@code PaymentUnknownStuckFindingProcessor} 가 정한다.
 *
 * <p><b>결제 아이디는 PG 주문번호와 같은 값이다.</b> 로그 · 알림 · 외부 AI 입력 · 예외 메시지에 싣지 않는다 — 그래서 {@link #toString()} 도 아이디를 내지 않는다.
 *
 * @param paymentId 결제 아이디(양수)
 * @param approvalStartedAt 마지막 승인 요청 시작 시각(원천 범위 · 정렬 기준, 마이크로초 정밀도). UNKNOWN 진입 시각이 아니다
 * @param unknownReason 원천의 고정 사유 코드(계약의 일곱 값)
 */
public record PaymentUnknownCandidate(long paymentId, Instant approvalStartedAt, Reason unknownReason) {

    public PaymentUnknownCandidate {
        if (paymentId <= 0) {
            throw new IllegalArgumentException("paymentId");
        }
        Objects.requireNonNull(approvalStartedAt, "approvalStartedAt");
        Objects.requireNonNull(unknownReason, "unknownReason");
    }

    public Cursor cursor() {
        return new Cursor(approvalStartedAt, paymentId);
    }

    /** 한 스캔 안에서만 쓰는 다음 쪽의 제외 경계. */
    public record Cursor(Instant approvalStartedAt, long paymentId) {

        public Cursor {
            if (approvalStartedAt == null || approvalStartedAt.isBefore(Instant.EPOCH) || approvalStartedAt.getNano() % 1_000 != 0 || paymentId <= 0) {
                throw new IllegalArgumentException("결제 후보 커서가 올바르지 않습니다.");
            }
        }

        public boolean isInWindow(Instant fromInclusive, Instant cutoffExclusive) {
            return !approvalStartedAt.isBefore(fromInclusive) && approvalStartedAt.isBefore(cutoffExclusive);
        }

        public boolean isAfter(Cursor previous) {
            return approvalStartedAt.isAfter(previous.approvalStartedAt)
                || approvalStartedAt.equals(previous.approvalStartedAt) && paymentId > previous.paymentId;
        }

        @Override
        public String toString() {
            return "Cursor[approvalStartedAt=" + approvalStartedAt + "]";
        }
    }

    /** 결제 아이디(PG 주문번호와 같은 값)를 내지 않는다 — 실수로 로그 · 단언 메시지에 찍혀도 새지 않게. */
    @Override
    public String toString() {
        return "PaymentUnknownCandidate[approvalStartedAt=" + approvalStartedAt + ", unknownReason=" + unknownReason + "]";
    }

    /** 원천이 주는 결과 미확정 사유 — payment {@code PaymentUnknownCandidateInfo.Reason} 계약 목록과 같다. 그 밖의 값은 계약 위반이다. */
    public enum Reason {
        /** PG 승인 응답 시간 초과. */
        TIMEOUT,
        /** PG 5xx. */
        SERVER_ERROR,
        /** PG 가 이미 처리됨을 응답했다. */
        ALREADY_PROCESSED,
        /** PG 응답이 계약과 다르다. */
        CONTRACT,
        /** 승인 결과가 요청과 맞지 않는다. */
        APPROVAL_MISMATCH,
        /** 승인 진행 중 상태가 오래 남았다. */
        STALE_IN_PROGRESS,
        /** 자동 재조회를 멈추고 운영자 수동 검토로 넘겼다 — 기준 시간 없이 바로 긴급이다. */
        MANUAL_REVIEW
    }
}
