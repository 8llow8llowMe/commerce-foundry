package com.commercefoundry.domainlayer.salesreport.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 매출 리포트 기간 — 매장 시간대 날짜로 시작일 · 종료일(둘 다 포함)이다 ({@code sales-report.md} §7).
 * 일간은 하루, 주간은 월요일 ~ 일요일, 월간은 1일 ~ 말일이다. 직전 기간은 같은 단위의 바로 앞 기간(전날 · 전주 · 전월)이다 — 월간은 달력 월이라 길이가 다를 수 있다.
 */
public record SalesReportPeriod(Type type, LocalDate startDate, LocalDate endDate) {

    public SalesReportPeriod {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(startDate, "startDate");
        Objects.requireNonNull(endDate, "endDate");
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("종료일이 시작일보다 앞설 수 없습니다.");
        }
    }

    /** 리포트 단위. 어드민 화면 표에 보이므로 {@code {code, name, description}} 으로 내린다. */
    @Getter
    @RequiredArgsConstructor
    public enum Type implements CodeNameDescribable {

        DAILY("일간", "하루치 매출입니다."),
        WEEKLY("주간", "월요일부터 일요일까지의 매출입니다."),
        MONTHLY("월간", "1일부터 말일까지의 매출입니다.");

        private final String displayName;
        private final String description;
    }

    /** {@code day} 가 속한 기간. */
    public static SalesReportPeriod containing(Type periodType, LocalDate day) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(day, "day");
        return switch (periodType) {
            case DAILY -> new SalesReportPeriod(periodType, day, day);
            case WEEKLY -> {
                LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                yield new SalesReportPeriod(periodType, monday, monday.plusDays(6));
            }
            case MONTHLY -> new SalesReportPeriod(periodType, day.withDayOfMonth(1), day.with(TemporalAdjusters.lastDayOfMonth()));
        };
    }

    /** 오늘 바로 앞에 끝난 기간 — 일간은 어제, 주간은 지난주 월 ~ 일, 월간은 지난달. */
    public static SalesReportPeriod latestFinished(Type periodType, LocalDate today) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(today, "today");
        return switch (periodType) {
            case DAILY -> containing(periodType, today.minusDays(1));
            case WEEKLY -> containing(periodType, today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusDays(1));
            case MONTHLY -> containing(periodType, today.withDayOfMonth(1).minusDays(1));
        };
    }

    /** 같은 단위의 바로 앞 기간 — 증감 비교의 기준이다. */
    public SalesReportPeriod previous() {
        return containing(type, startDate.minusDays(1));
    }

    /** 오늘(매장 시간대) 전에 끝났는가 — 끝나지 않은 기간은 리포트를 만들지 않는다. */
    public boolean isFinishedBefore(LocalDate today) {
        return endDate.isBefore(today);
    }

    /** 기간 안의 날짜 — 오래된 날짜 먼저. */
    public List<LocalDate> dates() {
        return startDate.datesUntil(endDate.plusDays(1)).toList();
    }
}
