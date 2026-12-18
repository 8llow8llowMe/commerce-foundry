package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.time.Instant;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 운영 비서 탐지 결과 한 건 (#224) — 종류 · 원천 아이디마다 한 행이고, 원천 건별 처리 상태의 정본이다.
 *
 * <p>{@code OPEN} 은 완전 스캔에서 보이지 않으면 {@code RESOLVED}, 원천 기준 시각이 조회 창 밖으로 나가면 {@code EXPIRED} 로만 닫힌다.
 * 닫힌 결과가 다시 관측되면 같은 행이 새 회차로 {@code OPEN} 이 되고 알림 대기로 돌아간다. 전이는 이 레코드의 메서드로만 한다.
 * 알림 대기는 {@code OPEN} 이면서 아직 알리지 않았거나({@code alertedStage == null}) 알린 단계보다 단계가 올라간 경우다.
 * 같은 회차에서 단계가 내려가면 알린 단계도 함께 내려간다 — 내려간 것은 다시 알리지 않고, 그 뒤 다시 올라가면 알린다(예: 환불 실패 → 재시도 → 재실패).
 *
 * @param stage 원천 규칙이 정한 단계(1 이상). 단계가 올라가면 다시 알림 대기가 된다
 * @param alertedStage 마지막으로 알린 단계. 아직 알리지 않았으면 null
 * @param observedCount 이번 회차에서 이 결과를 본 스캔 수
 * @param occurredAt 원천 기준 시각(예: 결제 승인 시각). 조회 창 판정에 쓴다
 * @param resolvedAt 닫은 로컬 시각(RESOLVED · EXPIRED). OPEN 이면 null
 * @param version 낙관적 락 버전. 아직 저장하지 않은 새 결과면 null
 */
public record AssistantFinding(
    long id, AssistantFindingType type, long sourceId, Status status, int stage, Severity severity, Integer alertedStage,
    int observedCount, Instant occurredAt, Instant firstDetectedAt, Instant lastSeenAt, Instant resolvedAt, Long version
) {

    public AssistantFinding {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(firstDetectedAt, "firstDetectedAt");
        Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        if (id <= 0 || sourceId <= 0) {
            throw new IllegalArgumentException("id");
        }
        if (stage < 1 || observedCount < 1 || alertedStage != null && alertedStage < 1) {
            throw new IllegalArgumentException("stage");
        }
        if (firstDetectedAt.isAfter(lastSeenAt)) {
            throw new IllegalArgumentException("firstDetectedAt");
        }
        if ((status == Status.OPEN) != (resolvedAt == null)) {
            throw new IllegalArgumentException("resolvedAt");
        }
    }

    /** 처음 본 원천으로 새 결과를 연다. 알림 대기다. */
    public static AssistantFinding open(long id, AssistantFindingType type, AssistantFindingObservation.Item item, Instant now) {
        Objects.requireNonNull(item, "item");
        return new AssistantFinding(id, type, item.sourceId(), Status.OPEN, item.stage(), item.severity(), null, 1, item.occurredAt(), now, now, null, null);
    }

    /**
     * 이번 스캔에서 보였다. {@code OPEN} 이면 단계 · 심각도 · 기준 시각 · 마지막 관측을 갱신하고, 닫혀 있으면 새 회차로 다시 연다
     * (첫 탐지 시각 · 관측 수를 새로 세고 알림 대기로 돌린다).
     */
    public AssistantFinding observe(AssistantFindingObservation.Item item, Instant now) {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(now, "now");
        if (item.sourceId() != sourceId) {
            throw new IllegalArgumentException("sourceId");
        }
        if (status != Status.OPEN) {
            return new AssistantFinding(id, type, sourceId, Status.OPEN, item.stage(), item.severity(), null, 1, item.occurredAt(), now, now, null, version);
        }
        int count = observedCount == Integer.MAX_VALUE ? observedCount : observedCount + 1;
        Integer alerted = alertedStage == null ? null : Math.min(alertedStage, item.stage());
        return new AssistantFinding(id, type, sourceId, status, item.stage(), item.severity(), alerted, count, item.occurredAt(), firstDetectedAt,
            later(lastSeenAt, now), null, version);
    }

    /** 완전 스캔의 조회 창 안에서 보이지 않았다. {@code OPEN} 만 닫을 수 있다. */
    public AssistantFinding resolve(Instant now) {
        return close(Status.RESOLVED, now);
    }

    /** 원천 기준 시각이 조회 창보다 이르다 — 더 관측할 수 없어 해소로 보지 않고 만료로 닫는다. {@code OPEN} 만 닫을 수 있다. */
    public AssistantFinding expire(Instant now) {
        return close(Status.EXPIRED, now);
    }

    public boolean alertPending() {
        return status == Status.OPEN && (alertedStage == null || alertedStage < stage);
    }

    /** 지금 단계를 알렸다고 표시한다. 알림 대기가 아니면 거절한다. */
    public AssistantFinding markAlerted() {
        if (!alertPending()) {
            throw new IllegalStateException("Assistant finding is not waiting for an alert");
        }
        return new AssistantFinding(id, type, sourceId, status, stage, severity, stage, observedCount, occurredAt, firstDetectedAt, lastSeenAt, null, version);
    }

    private AssistantFinding close(Status closed, Instant now) {
        Objects.requireNonNull(now, "now");
        if (status != Status.OPEN) {
            throw new IllegalStateException("Only an open assistant finding can be closed");
        }
        return new AssistantFinding(id, type, sourceId, closed, stage, severity, alertedStage, observedCount, occurredAt, firstDetectedAt, lastSeenAt,
            later(lastSeenAt, now), version);
    }

    /** 인스턴스 간 시계 차로 지금이 이전 기록보다 이를 수 있다 — 시각을 뒤로 돌리지 않는다. */
    private static Instant later(Instant previous, Instant now) {
        return now.isAfter(previous) ? now : previous;
    }

    /** 처리 상태. 어드민 탐지 결과 목록이 {@code {code, name, description}} 으로 내린다 (#224 P3-1). */
    @Getter
    @RequiredArgsConstructor
    public enum Status implements CodeNameDescribable {
        OPEN("확인 필요", "아직 처리되지 않아 확인이 필요한 건입니다."),
        RESOLVED("해소", "다음 확인에서 더 이상 보이지 않아 닫혔습니다."),
        EXPIRED("만료", "조회 기간이 지나 더 확인할 수 없어 닫혔습니다.");

        private final String displayName;
        private final String description;
    }

    /** 심각도. 어드민 탐지 결과 목록이 {@code {code, name, description}} 으로 내린다 (#224 P3-1). */
    @Getter
    @RequiredArgsConstructor
    public enum Severity implements CodeNameDescribable {
        INFO("안내", "참고로 알려 드리는 건입니다."),
        WARNING("주의", "기준 시간이 지나 확인이 필요한 건입니다."),
        CRITICAL("긴급", "처리에 실패해 바로 확인이 필요한 건입니다.");

        private final String displayName;
        private final String description;
    }
}
