package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Observation;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "support_cs_daily_metrics", comment = "상담 이벤트 일별 집계",
    check = {
        @CheckConstraint(name = "ck_support_cs_daily_metrics_counts",
            constraint = "received_count >= 0 and handoff_requested_count between 0 and received_count"
                + " and resolved_count >= 0 and closed_count >= 0"
                + " and unconfirmed_ai_closure_candidate_count between 0 and resolved_count"),
        @CheckConstraint(name = "ck_support_cs_daily_metrics_ai_usage_observation",
            constraint = "(ai_usage_captured_at is null) = (ai_usage_groups is null)")
    })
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

    @Column(comment = "같은 집계 컷오프로 보존된 AI 사용량 원장을 실제 확인한 UTC 시각")
    private Instant aiUsageCapturedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(comment = "확인한 기능 공급자 모델 통화별 AI 토큰과 비용 그룹, 빈 배열은 미관측")
    private List<Group> aiUsageGroups;

    public void captureAiUsage(Observation observation) {
        aiUsageCapturedAt = observation.capturedAt();
        aiUsageGroups = observation.groups();
    }
}
