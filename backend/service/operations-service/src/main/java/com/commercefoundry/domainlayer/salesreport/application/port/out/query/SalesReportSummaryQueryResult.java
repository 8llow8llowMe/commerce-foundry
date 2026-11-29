package com.commercefoundry.domainlayer.salesreport.application.port.out.query;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 리포트 목록 한 줄 — 결과 JSON 을 읽지 않는다. JPQL 생성자 결과라 아이디 칸이 wrapper 타입이다.
 *
 * @param jobId 만든 작업 아이디. 없으면 null
 */
public record SalesReportSummaryQueryResult(Long reportId, SalesReportPeriod.Type periodType, LocalDate startDate, LocalDate endDate,
                                            SalesReport.Source source, Long jobId, String definitionVersion, Instant generatedAt) {
}
