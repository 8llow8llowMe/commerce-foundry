package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "support_cs_daily_metrics", comment = "상담 이벤트 일별 집계",
    check = @CheckConstraint(name = "ck_support_cs_daily_metrics_counts",
        constraint = "received_count >= 0 and handoff_requested_count between 0 and received_count"
            + " and resolved_count >= 0 and closed_count >= 0"
            + " and unconfirmed_ai_closure_candidate_count between 0 and resolved_count"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ConversationDailyMetricsEntity {
    @Id
    @Column(comment = "일별 집계 기준일 (Asia/Seoul)")
    private LocalDate metricDate;

    @Column(nullable = false, comment = "제외 경계인 관측 기준 시각 (UTC, 마이크로초)")
    private Instant asOf;

    @Column(nullable = false, comment = "최초 고객 메시지 기준 상담 접수 건수 및 이관률 분모")
    private long receivedCount;

    @Column(nullable = false, comment = "접수 대화 중 이관 요청이 관측된 대화 수")
    private long handoffRequestedCount;

    @Column(nullable = false, comment = "첫 종료 전이가 RESOLVED인 대화 수")
    private long resolvedCount;

    @Column(nullable = false, comment = "첫 종료 전이가 CLOSED인 대화 수")
    private long closedCount;

    @Column(nullable = false, comment = "AI 미확인 종료 후보 수")
    private long unconfirmedAiClosureCandidateCount;
}
