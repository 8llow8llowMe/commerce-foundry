package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;

/** 날짜를 확정한 정기 매출 리포트 작업의 등록 키. */
public final class SalesReportSchedule {

    private SalesReportSchedule() {
    }

    public static String dedupKey(SalesReportPeriod period) {
        return "sales-report:scheduled:" + period.type().name() + ":" + period.startDate();
    }
}
