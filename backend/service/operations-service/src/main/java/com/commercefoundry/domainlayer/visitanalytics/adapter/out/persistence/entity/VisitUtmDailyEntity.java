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
 * JDBC 수집 어댑터에서 원자적으로 갱신하는 UTM 조합별 일간 유입 수의 스키마를 정의한다 (#226). 기본 키에 null 을 둘 수 없어 빠진 값은
 * 빈 문자열로 적고 응답에서 {@code null} 로 바꾼다. 세 값이 모두 없는 유입은 적지 않는다.
 */
@Entity
@IdClass(VisitUtmDailyEntity.Key.class)
@Table(name = "visit_utm_daily", comment = "UTM 조합별 일간 유입 수",
    indexes = @Index(name = "idx_visit_utm_daily_visit_day", columnList = "visit_day"),
    check = @CheckConstraint(name = "ck_visit_utm_daily_counts", constraint = "landing_count >= 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitUtmDailyEntity {

    @Id
    @Column(name = "visit_day", nullable = false, comment = "한국 시간 기준 수집일")
    private LocalDate visitDay;

    @Id
    @Column(name = "utm_source", nullable = false, length = 50, comment = "utm_source(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *")
    private String utmSource;

    @Id
    @Column(name = "utm_medium", nullable = false, length = 50, comment = "utm_medium(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *")
    private String utmMedium;

    @Id
    @Column(name = "utm_campaign", nullable = false, length = 50, comment = "utm_campaign(소문자), 없으면 빈 문자열, 하루 상한을 넘은 조합은 *")
    private String utmCampaign;

    @Column(name = "landing_count", nullable = false, comment = "탭 세션의 첫 페이지 조회 수(유입 수)")
    private long landingCount;

    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private LocalDate visitDay;
        private String utmSource;
        private String utmMedium;
        private String utmCampaign;
    }
}
