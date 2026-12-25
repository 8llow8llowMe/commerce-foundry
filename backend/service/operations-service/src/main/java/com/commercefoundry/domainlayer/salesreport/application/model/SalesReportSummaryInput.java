package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;

/** 같은 읽기 트랜잭션에서 확정한 요약 원천 — 저장 리포트와 기록이 없는 날의 근거. */
public record SalesReportSummaryInput(SalesReport report, SalesReportZeroSales zeroSales) {
}
