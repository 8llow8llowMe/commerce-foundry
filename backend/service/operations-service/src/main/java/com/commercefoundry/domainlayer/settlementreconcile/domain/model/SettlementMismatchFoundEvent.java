package com.commercefoundry.domainlayer.settlementreconcile.domain.model;

/**
 * 정산 대사 작업이 새로 맞지 않는 거래를 찾았다는 사실 (#219 PR2). 어드민 알림 센터({@code notification} 의 {@code adapter/in/event})가 받아 알림을 남긴다 —
 * 다른 컨텍스트는 이 domain 타입만 읽고 자기 UseCase 를 부른다 ({@code architecture-guide.md} §3 허용 목록).
 *
 * <p>건수만 싣는다. 결제키 · 주문번호 · 금액 · 거래키는 이 값에도 알림에도 없다.
 *
 * @param jobId 대사를 돌린 작업 아이디 — 알림이 연결할 작업 상세 화면의 키
 * @param newMismatchCount 이번 시도에서 새로 열리거나 다시 열린 불일치 합계 (1 이상)
 */
public record SettlementMismatchFoundEvent(long jobId, long newMismatchCount) {

    public SettlementMismatchFoundEvent {
        if (jobId <= 0 || newMismatchCount <= 0) {
            throw new IllegalArgumentException("settlement mismatch event");
        }
    }
}
