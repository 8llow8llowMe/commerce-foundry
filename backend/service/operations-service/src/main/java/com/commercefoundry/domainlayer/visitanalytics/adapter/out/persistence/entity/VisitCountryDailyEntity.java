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

@Entity
@IdClass(VisitCountryDailyEntity.Key.class)
@Table(name = "visit_country_daily", comment = "국가별 일간 유입 수",
    indexes = @Index(name = "idx_visit_country_daily_visit_day", columnList = "visit_day"),
    check = {
        @CheckConstraint(name = "ck_visit_country_daily_code",
            constraint = "country_code = '' or (char_length(country_code) = 2 and ltrim(country_code, 'ABCDEFGHIJKLMNOPQRSTUVWXYZ') = '')"),
        @CheckConstraint(name = "ck_visit_country_daily_count", constraint = "landing_count >= 0")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitCountryDailyEntity {

    @Id
    @Column(name = "visit_day", nullable = false, comment = "한국 시간 기준 유입일")
    private LocalDate visitDay;

    @Id
    @Column(name = "country_code", nullable = false, length = 2, comment = "ISO 3166-1 alpha-2 국가 코드, 미확인은 빈 문자열")
    private String countryCode;

    @Column(name = "landing_count", nullable = false, comment = "탭 세션의 첫 페이지 조회 수")
    private long landingCount;

    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private LocalDate visitDay;
        private String countryCode;
    }
}
