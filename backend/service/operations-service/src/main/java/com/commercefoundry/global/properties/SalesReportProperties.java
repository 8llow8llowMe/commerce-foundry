package com.commercefoundry.global.properties;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 일별 매출 요약 집계 작업 {@code SALES_DAILY_AGGREGATE} (#220, {@code sales-report.md}). <b>기본 OFF</b> — 꺼져 있으면 작업이 실행돼도 원천을 부르지 않고
 * 업무 실패({@code SALES_REPORT_DISABLED}, 재시도 없음)로 끝난다. 핸들러는 늘 등록된다(정기 작업 플래너가 핸들러 없는 종류면 기동하지 않는다).
 *
 * @param enabled 집계 실행 여부. 운영 DDL(sales_daily_* 세 테이블) 적용 뒤 켠다
 * @param zone 매장 시간대 — 하루의 경계(그날 00:00 ~ 다음 날 00:00)를 이 시간대로 정한다. 코드에 고정하지 않는다
 * @param recomputeDays 정기 실행이 다시 집계하는 최근 일수(어제부터 거꾸로). 1 ~ {@value #MAX_RECOMPUTE_DAYS}, 기본 {@value #DEFAULT_RECOMPUTE_DAYS}.
 *     반품은 구매 확정 전까지 받고 자동 구매 확정은 배송 완료 뒤 7일이라 결제일로부터 배송 기간 + 7일 안팎에 끝난다 — 그 뒤의 늦은 환불은 이 창 밖이면 반영되지 않는다
 * @param dailyTrendEnabled 신규 매출 리포트에 일별 순매출을 저장할지 여부. 기본 false로 v1을 생성한다
 */
@ConfigurationProperties("operations.sales-report")
public record SalesReportProperties(boolean enabled, ZoneId zone, Integer recomputeDays, @DefaultValue("false") boolean dailyTrendEnabled) {

    public static final int DEFAULT_RECOMPUTE_DAYS = 30;
    /** 원천 집계 API 의 31일 창과 무관하게 하루씩 부른다. 작업 시간 상한(20분) 안에 끝나는 범위로 묶는다. */
    public static final int MAX_RECOMPUTE_DAYS = 62;

    public SalesReportProperties {
        if (zone == null) {
            throw new IllegalArgumentException("operations.sales-report.zone 이 없습니다 — 매장 시간대를 설정합니다.");
        }
        recomputeDays = recomputeDays == null ? DEFAULT_RECOMPUTE_DAYS : recomputeDays;
        if (recomputeDays < 1 || recomputeDays > MAX_RECOMPUTE_DAYS) {
            throw new IllegalArgumentException("operations.sales-report.recompute-days 는 1 ~ " + MAX_RECOMPUTE_DAYS + " 이어야 합니다: " + recomputeDays);
        }
    }
}
