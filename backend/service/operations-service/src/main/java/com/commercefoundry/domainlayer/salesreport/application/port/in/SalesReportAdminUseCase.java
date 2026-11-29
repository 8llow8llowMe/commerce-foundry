package com.commercefoundry.domainlayer.salesreport.application.port.in;

import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportAdminResponse;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.persistence.dto.PageResponse;
import java.time.LocalDate;

/** 어드민 매출 리포트 — 생성 요청 · 목록 · 상세 (#220 PR3b). */
public interface SalesReportAdminUseCase {

    /**
     * 리포트 작업을 등록한다(비동기). 같은 요청 키의 작업이 대기 · 실행 중이면 그 작업을 돌려준다.
     *
     * @param date 없으면 매장 시간대 오늘 바로 앞에 끝난 기간
     */
    SalesReportAdminResponse.Accepted register(long memberId, String requestKey, SalesReportPeriodUnit periodUnit, LocalDate date);

    /** @param periodUnit 없으면 전체 */
    PageResponse<SalesReportAdminItem> getReports(SalesReportPeriodUnit periodUnit, int page, int size);

    SalesReportAdminResponse getReport(long reportId);
}
