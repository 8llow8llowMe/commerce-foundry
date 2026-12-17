package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 탐지 종류별 스캔 상태 (#224) — 종류마다 한 행이고, 저장 트랜잭션이 이 행을 NOWAIT 로 잠가 같은 종류의 저장을 직렬화한다.
 *
 * <p>불변식: 마지막 스캔이 완전했으면 사유가 없고 {@code lastCompleteScanAt == lastScanAt}, 완전하지 않았으면 사유가 있고
 * {@code lastCompleteScanAt} 은 없거나 그보다 이르다.
 *
 * @param lastScanAt 마지막으로 반영한 스캔(원천 실패 포함)의 관측 시작 시각. 다음 스캔은 이보다 엄격히 뒤여야 한다
 * @param lastCompleteScanAt 마지막 완전 스캔의 관측 시작 시각. 아직 없으면 null
 * @param incompleteReason 마지막 스캔이 완전하지 않았던 사유 코드(잘림 · 원천 실패 등). 완전했으면 null
 * @param lastAlertAt 이 종류로 마지막 알림을 저장한 로컬 시각. 없으면 null
 * @param version 낙관적 락 버전. 아직 저장하지 않았으면 null
 */
public record AssistantFindingScan(
    AssistantFindingType type, Instant lastScanAt, Instant lastCompleteScanAt, String incompleteReason, Instant lastAlertAt, Long version
) {

    public static final int REASON_MAX_LENGTH = 32;
    private static final Pattern REASON = Pattern.compile("[A-Z][A-Z0-9_]{0," + (REASON_MAX_LENGTH - 1) + "}");

    public AssistantFindingScan {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(lastScanAt, "lastScanAt");
        if (incompleteReason == null) {
            if (!lastScanAt.equals(lastCompleteScanAt)) {
                throw new IllegalArgumentException("lastCompleteScanAt");
            }
        } else {
            requireReason(incompleteReason);
            if (lastCompleteScanAt != null && !lastCompleteScanAt.isBefore(lastScanAt)) {
                throw new IllegalArgumentException("lastCompleteScanAt");
            }
        }
    }

    /** 사유 코드 형식(대문자 · 숫자 · 밑줄, 32자 이하). 원문 예외 · 원격 본문을 사유로 넣지 않는다. */
    public static String requireReason(String reason) {
        if (reason == null || !REASON.matcher(reason).matches()) {
            throw new IllegalArgumentException("incompleteReason");
        }
        return reason;
    }

    /** 그 종류의 첫 스캔. */
    public static AssistantFindingScan first(AssistantFindingObservation observation) {
        var at = observation.observedAt();
        return new AssistantFindingScan(observation.type(), at, observation.complete() ? at : null, observation.incompleteReason(), null, null);
    }

    /** 그 종류의 첫 스캔이 원천을 읽지 못했다. */
    public static AssistantFindingScan firstFailure(AssistantFindingType type, Instant observedAt, String reason) {
        return new AssistantFindingScan(type, AssistantFindingObservation.micros(observedAt, "observedAt"), null, requireReason(reason), null, null);
    }

    /** 이 관측 시작 시각의 스캔을 반영할 수 있는가 — 마지막 반영보다 엄격히 뒤여야 한다. */
    public boolean accepts(Instant observedAt) {
        return observedAt.isAfter(lastScanAt);
    }

    public AssistantFindingScan accept(AssistantFindingObservation observation) {
        requireNext(observation.type(), observation.observedAt());
        var at = observation.observedAt();
        return new AssistantFindingScan(type, at, observation.complete() ? at : lastCompleteScanAt, observation.incompleteReason(), lastAlertAt, version);
    }

    /** 원천을 읽지 못한 스캔. 탐지 결과는 그대로 두고 시각 · 사유만 남긴다. */
    public AssistantFindingScan fail(Instant observedAt, String reason) {
        var at = AssistantFindingObservation.micros(observedAt, "observedAt");
        requireNext(type, at);
        return new AssistantFindingScan(type, at, lastCompleteScanAt, requireReason(reason), lastAlertAt, version);
    }

    /** 이 종류로 알림을 저장했다. 인스턴스 간 시계 차로 시각이 뒤로 가지 않게 둔다. */
    public AssistantFindingScan alerted(Instant at) {
        Objects.requireNonNull(at, "at");
        var alertAt = lastAlertAt != null && lastAlertAt.isAfter(at) ? lastAlertAt : at;
        return new AssistantFindingScan(type, lastScanAt, lastCompleteScanAt, incompleteReason, alertAt, version);
    }

    private void requireNext(AssistantFindingType other, Instant observedAt) {
        if (other != type) {
            throw new IllegalArgumentException("type");
        }
        if (!accepts(observedAt)) {
            throw new IllegalStateException("Assistant finding scan is not newer than the last accepted scan");
        }
    }
}
