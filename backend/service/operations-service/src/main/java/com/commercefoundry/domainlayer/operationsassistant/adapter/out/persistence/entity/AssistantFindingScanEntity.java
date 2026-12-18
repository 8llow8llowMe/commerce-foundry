package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 탐지 종류별 스캔 상태 (#224). 저장 트랜잭션이 이 행을 NOWAIT 로 잠가 같은 종류의 저장을 직렬화한다. 알림 보존 정리는 이 행을 지우지 않는다.
 * 상태 CHECK 의 완전 스캔 쪽은 {@code last_complete_scan_at is not null} 을 따로 건다 — 없으면 null 비교가 UNKNOWN 이 되어 CHECK 를 통과한다.
 */
@Entity
@Table(name = "assistant_finding_scan", comment = "운영 비서 탐지 종류별 스캔 상태 (종류마다 한 행)", check = {
    @CheckConstraint(name = "ck_assistant_finding_scan_state",
        constraint = "(incomplete_reason is null and last_complete_scan_at is not null and last_complete_scan_at = last_scan_at)"
            + " or (incomplete_reason is not null and (last_complete_scan_at is null or last_complete_scan_at < last_scan_at))")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AssistantFindingScanEntity extends BaseEntity {

    @Id
    @Column(name = "type", length = AssistantFindingType.MAX_LENGTH, comment = "탐지 종류. CHECK 없음")
    private String type;

    @Column(name = "last_scan_at", nullable = false, comment = "마지막으로 반영한 스캔(원천 실패 포함)의 관측 시작 시각. 다음 스캔은 이보다 뒤여야 한다")
    private Instant lastScanAt;

    @Column(name = "last_complete_scan_at", comment = "마지막 완전 스캔의 관측 시작 시각. 아직 없으면 null")
    private Instant lastCompleteScanAt;

    @Column(name = "incomplete_reason", length = AssistantFindingScan.REASON_MAX_LENGTH, comment = "마지막 스캔이 완전하지 않았던 사유 코드. 완전했으면 null")
    private String incompleteReason;

    @Column(name = "last_alert_at", comment = "이 종류로 마지막 알림을 저장한 로컬 시각")
    private Instant lastAlertAt;

    @Version
    @Column(name = "version", nullable = false, comment = "낙관적 락 버전")
    private Long version;

    public AssistantFindingScanEntity(AssistantFindingScan scan) {
        if (scan.version() != null) {
            throw new IllegalArgumentException("Only a new assistant finding scan can be inserted");
        }
        type = scan.type().name();
        apply(scan);
    }

    /** 잠근 행에만 쓴다. 다른 버전에서 판정한 상태로 덮지 않는다. */
    public void accept(AssistantFindingScan scan) {
        if (!type.equals(scan.type().name()) || !Objects.equals(version, scan.version())) {
            throw new IllegalStateException("Assistant finding scan changed during the scan");
        }
        apply(scan);
    }

    public AssistantFindingScan toDomain() {
        return new AssistantFindingScan(AssistantFindingType.valueOf(type), lastScanAt, lastCompleteScanAt, incompleteReason, lastAlertAt, version);
    }

    private void apply(AssistantFindingScan scan) {
        lastScanAt = scan.lastScanAt();
        lastCompleteScanAt = scan.lastCompleteScanAt();
        incompleteReason = scan.incompleteReason();
        lastAlertAt = scan.lastAlertAt();
    }
}
