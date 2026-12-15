package com.commercefoundry.global.properties;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 정기 매출 리포트 등록 (#220, {@code sales-report.md} §7-6). <b>기본 OFF</b>. 단위마다 매장 시간대({@code operations.sales-report.zone}) 시각이 지나면
 * 가장 최근 완료 기간을 날짜 고정 작업으로 한 번 등록한다. 시각은 일별 요약 집계(06:00) 뒤에 둔다.
 *
 * @param enabled 등록 주기를 돌릴지 여부. {@code operations.sales-report.enabled} 를 먼저 켠다
 * @param initialDelay 기동 뒤 첫 등록까지 기다리는 시간 (0 이상)
 * @param fixedDelay 앞 등록이 끝난 뒤 다음 등록까지 기다리는 시간 (0 보다 크게)
 * @param dailyAt 일간(어제) 리포트를 등록하기 시작하는 시각
 * @param weeklyAt 주간(지난주 월 ~ 일) 리포트를 등록하기 시작하는 시각 — 월요일 이 시각부터
 * @param monthlyAt 월간(지난달) 리포트를 등록하기 시작하는 시각 — 1일 이 시각부터
 */
@ConfigurationProperties("operations.sales-report.schedule")
public record SalesReportScheduleProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("1m") Duration initialDelay,
    @DefaultValue("1m") Duration fixedDelay,
    @DefaultValue("07:00") LocalTime dailyAt,
    @DefaultValue("07:30") LocalTime weeklyAt,
    @DefaultValue("08:00") LocalTime monthlyAt
) {

    public SalesReportScheduleProperties {
        Objects.requireNonNull(initialDelay, "operations.sales-report.schedule.initial-delay 설정이 없습니다.");
        Objects.requireNonNull(fixedDelay, "operations.sales-report.schedule.fixed-delay 설정이 없습니다.");
        Objects.requireNonNull(dailyAt, "operations.sales-report.schedule.daily-at 설정이 없습니다.");
        Objects.requireNonNull(weeklyAt, "operations.sales-report.schedule.weekly-at 설정이 없습니다.");
        Objects.requireNonNull(monthlyAt, "operations.sales-report.schedule.monthly-at 설정이 없습니다.");
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("operations.sales-report.schedule.initial-delay 는 0 이상이어야 합니다: " + initialDelay);
        }
        if (fixedDelay.isZero() || fixedDelay.isNegative()) {
            throw new IllegalArgumentException("operations.sales-report.schedule.fixed-delay 는 0 보다 커야 합니다: " + fixedDelay);
        }
    }
}
