package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 운영 비서 탐지 결과 (#224). 종류 · 원천 아이디마다 한 행이고 상태 전이는 도메인 메서드 → merge(버전 비교)로만 한다.
 * {@code type} 에는 CHECK 를 두지 않는다 — 탐지 종류를 더해도 운영 DDL 이 필요 없다.
 */
@Entity
@Table(
    name = "assistant_finding",
    comment = "운영 비서 탐지 결과 (종류 · 원천별 한 행)",
    uniqueConstraints = @UniqueConstraint(name = "uk_assistant_finding_type_source_id", columnNames = {"type", "source_id"}),
    indexes = @Index(name = "idx_assistant_finding_status_type_last_seen_at", columnList = "status, type, last_seen_at"),
    check = {
        @CheckConstraint(name = "ck_assistant_finding_ids", constraint = "id > 0 and source_id > 0"),
        @CheckConstraint(name = "ck_assistant_finding_stage",
            constraint = "stage >= 1 and observed_count >= 1 and (alerted_stage is null or alerted_stage >= 1)"),
        @CheckConstraint(name = "ck_assistant_finding_resolved_at",
            constraint = "(status = 'OPEN' and resolved_at is null) or (status <> 'OPEN' and resolved_at is not null)"),
        @CheckConstraint(name = "ck_assistant_finding_chronology", constraint = "first_detected_at <= last_seen_at")
    }
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class AssistantFindingEntity extends BaseEntity {

    @Id
    @Column(name = "id", comment = "탐지 결과 아이디 (Snowflake)")
    private Long id;

    @Column(name = "type", nullable = false, length = AssistantFindingType.MAX_LENGTH, comment = "탐지 종류 (예: OVERDUE_FULFILLMENT). CHECK 없음")
    private String type;

    @Column(name = "source_id", nullable = false, comment = "원천 아이디 (종류별 외부 FK: 미출고는 order-service orders.id)")
    private Long sourceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16, comment = "처리 상태 (OPEN · RESOLVED · EXPIRED)")
    private AssistantFinding.Status status;

    @Column(name = "stage", nullable = false, comment = "원천 규칙이 정한 단계 (1 이상)")
    private int stage;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 16, comment = "심각도")
    private AssistantFinding.Severity severity;

    @Column(name = "alerted_stage", comment = "마지막으로 알린 단계. null 이면 알림 대기")
    private Integer alertedStage;

    @Column(name = "observed_count", nullable = false, comment = "이번 회차에서 이 결과를 본 스캔 수")
    private int observedCount;

    @Column(name = "occurred_at", nullable = false, comment = "원천 기준 시각 (예: 결제 승인 시각)")
    private Instant occurredAt;

    @Column(name = "first_detected_at", nullable = false, comment = "이번 회차를 처음 탐지한 로컬 시각")
    private Instant firstDetectedAt;

    @Column(name = "last_seen_at", nullable = false, comment = "마지막으로 본 로컬 시각")
    private Instant lastSeenAt;

    @Column(name = "resolved_at", comment = "닫은 로컬 시각 (RESOLVED · EXPIRED). OPEN 이면 null")
    private Instant resolvedAt;

    @Version
    @Column(name = "version", nullable = false, comment = "낙관적 락 버전")
    private Long version;

    /** 새 결과(version null)는 persist, 읽어 온 결과는 merge(버전 비교)로 간다. 생성 시각은 도메인에 없고 merge 가 덮지 않는다. */
    public static AssistantFindingEntity from(AssistantFinding finding) {
        return new AssistantFindingEntity(finding.id(), finding.type().name(), finding.sourceId(), finding.status(), finding.stage(), finding.severity(),
            finding.alertedStage(), finding.observedCount(), finding.occurredAt(), finding.firstDetectedAt(), finding.lastSeenAt(), finding.resolvedAt(),
            finding.version());
    }

    public AssistantFinding toDomain() {
        return new AssistantFinding(id, AssistantFindingType.valueOf(type), sourceId, status, stage, severity, alertedStage, observedCount, occurredAt,
            firstDetectedAt, lastSeenAt, resolvedAt, version);
    }
}
