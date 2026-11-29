package com.commercefoundry.domainlayer.visitanalytics.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

/** JDBC 수집 어댑터에서 원자적으로 갱신하는 페이지 종류별 일간 체류 시간 합계 · 건수의 스키마를 정의한다 (#226). */
@Entity
@IdClass(VisitDwellDailyEntity.Key.class)
@Table(name = "visit_dwell_daily", comment = "페이지 종류별 일간 체류 시간 합계 · 건수",
    indexes = @Index(name = "idx_visit_dwell_daily_visit_day", columnList = "visit_day"),
    check = @CheckConstraint(name = "ck_visit_dwell_daily_counts", constraint = "dwell_seconds >= 0 and sample_count >= 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitDwellDailyEntity {

    @Id
    @Column(name = "visit_day", nullable = false, comment = "한국 시간 기준 수집일")
    private LocalDate visitDay;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "page", nullable = false, length = 20, comment = "페이지 종류 (VisitPage)")
    private VisitPage page;

    @Column(name = "dwell_seconds", nullable = false, comment = "체류 시간 합계(초, 건당 최대 1800초로 자름)")
    private long dwellSeconds;

    @Column(name = "sample_count", nullable = false, comment = "체류 시간 보고 건수")
    private long sampleCount;

    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private LocalDate visitDay;
        private VisitPage page;
    }
}
