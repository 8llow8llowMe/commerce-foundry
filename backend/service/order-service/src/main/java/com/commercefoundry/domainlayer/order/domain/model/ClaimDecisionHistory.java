package com.commercefoundry.domainlayer.order.domain.model;

import java.time.Instant;

public record ClaimDecisionHistory(Kind kind, String reason, Instant decidedAt) {
    /**
     * 결정 종류 — 이름이 DB({@code claim_decision.kind}) · API 값이다. 선언 순서가 DB enum check 의 값 순서다(운영 DDL 과 같게 둔다).
     * {@link #ORDER_SETTLEMENT} 는 정리 불가 취소 · 반품의 주문 정리(#695 PR-2 · PR-4)다 — 운영 DDL({@code ddl/claim-decision-order-settlement.sql})이 먼저 적용돼야
     * 저장된다. 반품 정리(PR-4)도 같은 값이라 추가 DDL 은 없다.
     * 이 값의 행이 생긴 뒤에는 이 값을 모르는 이전 앱으로 롤백하지 않는다(그 클레임의 어드민 상세를 읽지 못한다) — 값을 더할 때마다 같다.
     */
    public enum Kind {
        REFUND_CONFIRMATION,
        COMPLETION,
        CANCELLATION_REJECTION,
        RETURN_REJECTION,
        ORDER_SETTLEMENT
    }
}
