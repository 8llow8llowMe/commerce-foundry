package com.commercefoundry.domainlayer.order.domain.model;

import java.time.Instant;

public record ClaimDecisionHistory(Kind kind, String reason, Instant decidedAt) {
    /**
     * 결정 종류 — 이름이 DB({@code claim_decision.kind}) · API 값이다. 선언 순서가 DB enum check 의 값 순서다(운영 DDL 과 같게 둔다).
     * {@link #ORDER_SETTLEMENT} 는 정리 불가 취소의 주문 정리(#695 PR-2)다 — 운영 DDL({@code ddl/claim-decision-order-settlement.sql})이 먼저 적용돼야 저장된다.
     */
    public enum Kind {
        REFUND_CONFIRMATION,
        COMPLETION,
        CANCELLATION_REJECTION,
        RETURN_REJECTION,
        ORDER_SETTLEMENT
    }
}
