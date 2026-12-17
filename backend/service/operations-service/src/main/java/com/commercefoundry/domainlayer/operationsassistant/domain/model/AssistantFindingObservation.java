package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * 한 종류의 탐지 스캔 결과 (#224) — 저장 경계 {@code AssistantFindingStateProcessor#record} 의 입력.
 *
 * <p>시각은 마이크로초로 자른다 — 저장 열(timestamptz)의 정밀도와 같아야 워터마크 비교가 저장 뒤에도 그대로다.
 *
 * @param observedAt 스캔이 원천을 읽기 시작한 로컬 시각. 같은 종류의 이전 수락 스캔보다 엄격히 뒤여야 저장한다(겹친 스캔의 늦은 반영 차단)
 * @param windowStart 원천 기준 시각 조회 창의 시작(포함). 이보다 이른 OPEN 결과는 더 관측할 수 없어 EXPIRED 로 닫는다
 * @param windowEnd 조회 창의 끝(제외, 관측 시작 이하). 완전 스캔은 창 안의 OPEN 결과 중 보이지 않은 것을 RESOLVED 로 닫는다
 * @param items 이번 스캔에서 본 원천. 원천 아이디가 겹치지 않고 기준 시각이 모두 창 안이다
 * @param incompleteReason null 이면 완전 스캔이다. 값이 있으면 잘린 스캔이라 보이지 않은 결과를 해소로 보지 않는다(사유 코드는 스캔 행에 남는다)
 */
public record AssistantFindingObservation(
    AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, List<Item> items, String incompleteReason
) {

    /** 한 스캔의 원천 건수 상한 — 저장 트랜잭션 크기를 묶는다. */
    public static final int MAX_ITEMS = 5_000;

    public AssistantFindingObservation {
        Objects.requireNonNull(type, "type");
        observedAt = micros(observedAt, "observedAt");
        windowStart = micros(windowStart, "windowStart");
        windowEnd = micros(windowEnd, "windowEnd");
        if (!windowStart.isBefore(windowEnd) || windowEnd.isAfter(observedAt)) {
            throw new IllegalArgumentException("window");
        }
        if (items == null || items.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("items");
        }
        items = List.copyOf(items);
        var sourceIds = new HashSet<Long>();
        for (var item : items) {
            if (!sourceIds.add(item.sourceId())) {
                throw new IllegalArgumentException("Duplicate assistant finding source");
            }
            if (item.occurredAt().isBefore(windowStart) || !item.occurredAt().isBefore(windowEnd)) {
                throw new IllegalArgumentException("Assistant finding source is outside the window");
            }
        }
        if (incompleteReason != null) {
            AssistantFindingScan.requireReason(incompleteReason);
        }
    }

    public static AssistantFindingObservation complete(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, List<Item> items
    ) {
        return new AssistantFindingObservation(type, observedAt, windowStart, windowEnd, items, null);
    }

    /** 잘린 스캔(쪽 수 상한 · 진행 없음 등). 사유는 대문자 코드다({@link AssistantFindingScan#requireReason}). */
    public static AssistantFindingObservation incomplete(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, List<Item> items, String reason
    ) {
        return new AssistantFindingObservation(type, observedAt, windowStart, windowEnd, items, AssistantFindingScan.requireReason(reason));
    }

    public boolean complete() {
        return incompleteReason == null;
    }

    static Instant micros(Instant instant, String name) {
        return Objects.requireNonNull(instant, name).truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * 스캔이 본 원천 한 건.
     *
     * @param sourceId 원천 아이디(종류별 — 미출고면 주문 아이디)
     * @param occurredAt 원천 기준 시각
     * @param stage 원천 규칙이 정한 단계(1 이상)
     */
    public record Item(long sourceId, Instant occurredAt, int stage, AssistantFinding.Severity severity) {

        public Item {
            if (sourceId <= 0) {
                throw new IllegalArgumentException("sourceId");
            }
            occurredAt = micros(occurredAt, "occurredAt");
            if (stage < 1) {
                throw new IllegalArgumentException("stage");
            }
            Objects.requireNonNull(severity, "severity");
        }
    }
}
