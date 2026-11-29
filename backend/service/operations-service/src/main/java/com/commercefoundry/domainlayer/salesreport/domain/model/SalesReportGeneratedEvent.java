package com.commercefoundry.domainlayer.salesreport.domain.model;

import java.util.Objects;

/**
 * 매출 리포트를 만들어 저장했다는 사실 (#220). 어드민 알림 센터({@code notification} 의 {@code adapter/in/event})가 받아 정기 생성분만 알린다 —
 * 다른 컨텍스트는 이 domain 타입만 읽고 자기 UseCase 를 부른다 ({@code architecture-guide.md} §3 허용 목록 5).
 *
 * <p>아이디 · 기간 · 생성 방식만 싣는다. 금액 · 상품 · 고객 정보는 없다.
 *
 * @param reportId 저장한 리포트 아이디 — 알림이 연결할 리포트 상세 화면의 키
 * @param jobId 리포트를 만든 작업 아이디
 */
public record SalesReportGeneratedEvent(long reportId, long jobId, SalesReportPeriod period, SalesReport.Source source) {

    public SalesReportGeneratedEvent {
        if (reportId < 1 || jobId < 1) {
            throw new IllegalArgumentException("sales report generated event");
        }
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(source, "source");
    }

    /** 정해 둔 일정이 만든 리포트인가 — 요청자가 없어 작업 완료 알림이 가지 않는다. */
    public boolean scheduled() {
        return source == SalesReport.Source.SCHEDULED;
    }
}
