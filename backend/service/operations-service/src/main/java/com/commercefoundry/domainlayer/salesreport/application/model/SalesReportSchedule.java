package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;

/** 날짜를 확정한 정기 매출 리포트 작업의 등록 키. */
public final class SalesReportSchedule {

    /** 매출 리포트 작업 종류의 정본 — 작업 처리기와 진입 어댑터(스케줄러)가 함께 참조한다. */
    public static final String JOB_TYPE = "SALES_REPORT";

    private SalesReportSchedule() {
    }

    public static String dedupKey(SalesReportPeriod period) {
        return "sales-report:scheduled:" + period.type().name() + ":" + period.startDate();
    }
}
