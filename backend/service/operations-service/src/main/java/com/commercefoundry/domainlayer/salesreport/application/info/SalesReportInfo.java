package com.commercefoundry.domainlayer.salesreport.application.info;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * 매출 리포트 한 건 — 목록은 {@code result} 가 null 이고 {@code notices} 가 비었다. 응답(식별자 문자열)은 Presenter 가 만든다.
 *
 * @param jobId 만든 작업 아이디. 없으면 null
 * @param result 상세의 리포트 내용(저장한 JSON 그대로). 목록이면 null
 * @param notices 상세의 안내 문구(리포트 내용의 {@code notices}). 목록이면 빈 목록
 */
public record SalesReportInfo(long reportId, SalesReportPeriod.Type periodType, LocalDate startDate, LocalDate endDate, SalesReport.Source source,
                              Long jobId, String definitionVersion, Instant generatedAt, JsonNode result, List<String> notices) {

    public SalesReportInfo {
        notices = notices == null ? List.of() : List.copyOf(notices);
    }
}
