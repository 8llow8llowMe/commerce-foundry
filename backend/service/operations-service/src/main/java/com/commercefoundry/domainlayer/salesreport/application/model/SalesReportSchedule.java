package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;

/** 날짜를 확정한 정기 매출 리포트 작업의 등록 키. */
public final class SalesReportSchedule {

    /** 매출 리포트 작업 종류 — 진입 어댑터(스케줄러)가 Processor 를 직접 보지 않게 여기서 내보낸다. */
    public static final String JOB_TYPE = SalesReportJobProcessor.TYPE;

    private SalesReportSchedule() {
    }

    public static String dedupKey(SalesReportPeriod period) {
        return "sales-report:scheduled:" + period.type().name() + ":" + period.startDate();
    }
}
