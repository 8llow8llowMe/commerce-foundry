package com.commercefoundry.domainlayer.visitanalytics.adapter.out.persistence.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * JDBC 수집 어댑터에서 원자적으로 갱신하는 유입 출처 호스트별 일간 유입 수의 스키마를 정의한다 (#226). 기본 키에 null 을 둘 수 없어
 * 직접 유입(출처 없음)은 빈 문자열로 적고, 응답에서 {@code null} 로 바꾼다. 경로 · 쿼리는 받지도 적지도 않는다.
 */
@Entity
@IdClass(VisitReferrerDailyEntity.Key.class)
@Table(name = "visit_referrer_daily", comment = "유입 출처 호스트별 일간 유입 수",
    indexes = @Index(name = "idx_visit_referrer_daily_visit_day", columnList = "visit_day"),
    check = @CheckConstraint(name = "ck_visit_referrer_daily_counts", constraint = "landing_count >= 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitReferrerDailyEntity {

    @Id
    @Column(name = "visit_day", nullable = false, comment = "한국 시간 기준 수집일")
    private LocalDate visitDay;

    @Id
    @Column(name = "referrer_host", nullable = false, length = 253, comment = "외부 출처 호스트 이름(소문자), 직접 유입은 빈 문자열, 하루 상한을 넘은 출처는 *")
    private String referrerHost;

    @Column(name = "landing_count", nullable = false, comment = "탭 세션의 첫 페이지 조회 수(유입 수)")
    private long landingCount;

    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private LocalDate visitDay;
        private String referrerHost;
    }
}
