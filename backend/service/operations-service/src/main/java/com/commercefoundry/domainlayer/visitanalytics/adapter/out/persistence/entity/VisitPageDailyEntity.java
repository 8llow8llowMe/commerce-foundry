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

/** JDBC 수집 어댑터에서 원자적으로 갱신하는 페이지 종류별 일간 조회 · 유입 수의 스키마를 정의한다 (#226). */
@Entity
@IdClass(VisitPageDailyEntity.Key.class)
@Table(name = "visit_page_daily", comment = "페이지 종류별 일간 조회 · 유입 수",
    indexes = @Index(name = "idx_visit_page_daily_visit_day", columnList = "visit_day"),
    check = @CheckConstraint(name = "ck_visit_page_daily_counts", constraint = "view_count >= 0 and landing_count >= 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VisitPageDailyEntity {

    @Id
    @Column(name = "visit_day", nullable = false, comment = "한국 시간 기준 수집일")
    private LocalDate visitDay;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "page", nullable = false, length = 20, comment = "페이지 종류 (VisitPage)")
    private VisitPage page;

    @Column(name = "view_count", nullable = false, comment = "동의 후 집계한 페이지 조회 수")
    private long viewCount;

    @Column(name = "landing_count", nullable = false, comment = "탭 세션의 첫 페이지 조회 수(유입 수, 고유 방문자 아님)")
    private long landingCount;

    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private LocalDate visitDay;
        private VisitPage page;
    }
}
