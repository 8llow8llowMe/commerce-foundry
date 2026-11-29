package com.commercefoundry.domainlayer.notification.application.port.in;

import java.time.LocalDate;

/** 정기 매출 리포트 준비 알림 (#220 PR3b). 실패는 안에서 고정 사유 로그로 끝내고 호출자에게 던지지 않는다 — 알림이 리포트 작업을 실패시키지 않는다. */
public interface SalesReportReadyAlertUseCase {

    /**
     * 활성 대표 관리자(ADMIN · OWNER)마다 알림 한 건을 남기고 커밋 뒤에 화면으로 민다. 운영자가 요청한 리포트는 부르지 않는다 — 그쪽은 작업 완료 알림이 간다.
     *
     * @param reportId 리포트 아이디 — 알림이 리포트 상세 화면으로 연결된다
     * @param periodName 기간 단위 이름 (일간 · 주간 · 월간)
     */
    void alert(long reportId, String periodName, LocalDate startDate, LocalDate endDate);
}
