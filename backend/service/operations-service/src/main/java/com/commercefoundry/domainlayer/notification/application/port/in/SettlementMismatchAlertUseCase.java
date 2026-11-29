package com.commercefoundry.domainlayer.notification.application.port.in;

/** 정산 대사 불일치 알림(#219 PR2). 실패는 안에서 고정 사유 로그로 끝내고 호출자에게 던지지 않는다 — 알림이 대사 작업을 실패시키지 않는다. */
public interface SettlementMismatchAlertUseCase {

    /**
     * 활성 대표 관리자(ADMIN · OWNER)마다 알림 한 건을 남기고 커밋 뒤에 화면으로 민다.
     *
     * @param jobId 대사를 돌린 작업 아이디 — 알림이 작업 상세 화면으로 연결된다
     * @param newMismatchCount 새로 맞지 않는 거래 건수 (1 이상)
     */
    void alert(long jobId, long newMismatchCount);
}
