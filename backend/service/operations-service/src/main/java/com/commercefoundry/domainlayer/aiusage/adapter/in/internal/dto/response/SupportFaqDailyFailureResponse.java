package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 상담 AI 호출일별 분류 건수. 요청 기간의 모든 날짜를 오름차순으로 담고 원장 행이 없는 날은 모두 0이다. */
public record SupportFaqDailyFailureResponse(LocalDate from, LocalDate to, String zone, Instant asOf, List<Day> days) {

    public record Day(
        LocalDate calledDate,
        long completedCount,
        long unusableCount,
        long failedCount,
        long timeoutCount,
        long pendingCount,
        long notSentCount,
        long abandonedCount
    ) {
    }
}
