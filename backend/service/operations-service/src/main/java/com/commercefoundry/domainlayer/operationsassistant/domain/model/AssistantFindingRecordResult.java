package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 탐지 스캔 반영 결과 (#224). 거부되면 아무것도 쓰지 않았고 건수는 0, 알림 대기는 비어 있다.
 *
 * @param rejection 거부 사유. 반영했으면 null
 * @param scan 반영 뒤 스캔 상태. 거부면 잠근 기존 상태이고, 그 종류의 첫 스캔이 거부되면 null
 * @param opened 새로 연 결과 수
 * @param reopened 닫혀 있다가 다시 보여 새 회차로 연 결과 수
 * @param updated 이미 OPEN 이었고 다시 본 결과 수
 * @param resolved 완전 스캔에서 보이지 않아 RESOLVED 로 닫은 수
 * @param expired 조회 창 밖으로 나가 EXPIRED 로 닫은 수
 * @param openCount 반영 뒤 그 종류의 OPEN 결과 수(이번에 보지 않은 OPEN 포함)
 * @param pendingAlerts 반영 뒤 알림 대기 결과(아이디 오름차순, 저장 뒤 버전). 알림을 저장했으면 같은 트랜잭션에서 그대로 {@code markAlerted} 에 넘긴다
 */
public record AssistantFindingRecordResult(
    Rejection rejection, AssistantFindingScan scan,
    int opened, int reopened, int updated, int resolved, int expired,
    int openCount, List<AssistantFinding> pendingAlerts
) {

    public AssistantFindingRecordResult {
        pendingAlerts = List.copyOf(Objects.requireNonNull(pendingAlerts, "pendingAlerts"));
    }

    public static AssistantFindingRecordResult rejected(Rejection rejection, AssistantFindingScan scan) {
        return new AssistantFindingRecordResult(Objects.requireNonNull(rejection, "rejection"), scan, 0, 0, 0, 0, 0, 0, List.of());
    }

    public boolean accepted() {
        return rejection == null;
    }

    /** 알림 대기 중 가장 높은 심각도. 대기가 없으면 비어 있다. */
    public Optional<AssistantFinding.Severity> highestPendingSeverity() {
        return pendingAlerts.stream().map(AssistantFinding::severity).max(Comparator.naturalOrder());
    }

    public enum Rejection {
        /** 관측 시작 시각이 저장 시점의 로컬 시각보다 뒤다. */
        FUTURE_OBSERVATION,
        /** 같은 종류에서 이미 반영한 스캔보다 늦지 않은 관측이다(겹친 스캔의 늦은 반영). */
        STALE_OBSERVATION
    }
}
