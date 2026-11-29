package com.commercefoundry.domainlayer.settlementreconcile.application.model;

import java.util.Objects;

/**
 * payment 정산 대사 호출의 실패를 고정 분류로 알린다 (선례: {@code ProductDraftGenerationRemoteFailure}). 원격 본문 · 원인 · 메시지를 갖지 않는다 —
 * 핸들러가 {@link Kind} 로 "그 날짜만 미완료" · "작업 전체 중단" 을 가른다.
 */
public final class SettlementReconcileFailure extends RuntimeException {

    /** 실패 분류. 재시도해도 되는지는 핸들러가 정한다 — 같은 매출일 재호출은 멱등이다. */
    public enum Kind {
        /** 같은 매출일의 다른 실행이 진행 중이거나 넘겨받았다(409 {@code SETTLEMENT_002}). 끝난 것이 아니다 — 그 날짜는 미완료로 두고 다시 확인한다. */
        IN_PROGRESS,
        /** payment 5xx(PG 수집 실패 · 시간 초과 포함) · 연결 실패 · 읽기 타임아웃 · 서킷 열림. 그 날짜는 미완료로 두고 다시 확인한다. */
        UNAVAILABLE,
        /** payment 쪽 정산 대사 기능이 꺼져 있다(409 {@code SETTLEMENT_001}). 다시 불러도 같다. */
        DISABLED,
        /** payment 가 요청을 거절했거나(그 밖의 4xx — 날짜 범위 · 인가 · 형식) 2xx 인데 응답이 계약과 다르다. 다시 불러도 같다. */
        REJECTED
    }

    private final Kind kind;

    public SettlementReconcileFailure(Kind kind) {
        super(null, null, false, true);
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    public Kind kind() {
        return kind;
    }
}
