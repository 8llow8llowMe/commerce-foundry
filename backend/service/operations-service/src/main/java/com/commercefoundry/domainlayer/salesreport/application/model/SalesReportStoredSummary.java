package com.commercefoundry.domainlayer.salesreport.application.model;

import java.util.List;

/** 요약 작업이 저장한 문장과 그때 확인한 매출 0 근거. */
public record SalesReportStoredSummary(List<String> lines, SalesReportZeroSales zeroSales) {

    public SalesReportStoredSummary {
        lines = List.copyOf(lines);
    }
}
