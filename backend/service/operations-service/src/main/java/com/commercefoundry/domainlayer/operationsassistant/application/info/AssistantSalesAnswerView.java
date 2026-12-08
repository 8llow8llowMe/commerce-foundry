package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;

/** 확정된 질문 범위와 원천 매출 리포트 작업의 관측값. */
public record AssistantSalesAnswerView(Scope scope, SourceJobStatus sourceJobStatus, Instant retryScheduledAt, AssistantSalesQuestionEvidence evidence) {

    /** 준비 시점에 확정한 매장 날짜 범위. 시작일과 종료일은 모두 포함한다. */
    public record Scope(String periodType, LocalDate startDate, LocalDate endDate, String zone, CurrencyCode currency, long sourceSalesReportJobId) {
    }

    /** 질문에 지정된 SALES_REPORT 원천 작업의 상태. */
    public enum SourceJobStatus {
        QUEUED,
        RUNNING,
        RETRY_WAITING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        LEASE_EXPIRED,
        UNAVAILABLE
    }
}
