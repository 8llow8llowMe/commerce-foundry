package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 선택한 통화의 저장 근거. 일별 값은 최소 화폐 단위이며, 기간 합계는 매일의 근거를 모두 대조했을 때만 제공한다. */
public record AssistantSalesQuestionEvidence(Status status, CurrencyCode currency, Source source, List<Day> dailyNetSales, Long periodNetSales) {

    public AssistantSalesQuestionEvidence {
        dailyNetSales = List.copyOf(dailyNetSales);
    }

    public static AssistantSalesQuestionEvidence unavailable(Status status, CurrencyCode currency, Source source) {
        return new AssistantSalesQuestionEvidence(status, currency, source, List.of(), null);
    }

    public enum Status {
        AVAILABLE,
        PARTIAL,
        SOURCE_JOB_MISSING,
        SOURCE_REPORT_UNVERIFIED,
        SOURCE_MISMATCH,
        LEGACY_DEFINITION,
        UNSUPPORTED_DEFINITION,
        MALFORMED_SNAPSHOT,
        CURRENCY_MISSING,
        DAILY_DATA_MISSING
    }

    public record Source(long jobId, Long reportId, Instant generatedAt, String definitionVersion) {

        public static Source job(long jobId) {
            return new Source(jobId, null, null, null);
        }
    }

    public record Day(LocalDate date, long netAmount) {
    }
}
