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
 * @param windowEnd 조회 창의 끝(제외, 관측 시작 이하)
 * @param coveredUntil 해소 판정 가능 구간의 끝(제외). {@code [windowStart, coveredUntil)} 의 원천은 이번 스캔이 빠짐없이 읽었다 — 그 구간의 OPEN 결과 중
 *     보이지 않은 것은 RESOLVED 로 닫는다. 완전 스캔이면 {@code windowEnd} 이고, 잘린 스캔이면 순회가 실제로 끝까지 읽은 시각(창 시작 이상 창 끝 이하)이다
 * @param items 이번 스캔에서 본 원천. 원천 아이디가 겹치지 않고 기준 시각이 모두 창 안이다({@code coveredUntil} 이후 시각의 행도 있을 수 있다)
 * @param incompleteReason null 이면 완전 스캔이다. 값이 있으면 잘린 스캔이라 {@code coveredUntil} 이후에서 보이지 않은 결과를 해소로 보지 않는다(사유 코드는 스캔 행에 남는다)
 */
public record AssistantFindingObservation(
    AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, Instant coveredUntil, List<Item> items,
    String incompleteReason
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
        coveredUntil = micros(coveredUntil, "coveredUntil");
        if (coveredUntil.isBefore(windowStart) || coveredUntil.isAfter(windowEnd) || incompleteReason == null && !coveredUntil.equals(windowEnd)) {
            throw new IllegalArgumentException("coveredUntil");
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
        return new AssistantFindingObservation(type, observedAt, windowStart, windowEnd, windowEnd, items, null);
    }

    /** 해소를 하나도 판정할 수 없는 잘린 스캔({@code coveredUntil = windowStart}). 사유는 대문자 코드다({@link AssistantFindingScan#requireReason}). */
    public static AssistantFindingObservation incomplete(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, List<Item> items, String reason
    ) {
        return incomplete(type, observedAt, windowStart, windowEnd, windowStart, items, reason);
    }

    /**
     * 잘린 스캔(쪽 수 상한 · 진행 없음 등). {@code [windowStart, coveredUntil)} 은 끝까지 읽었으므로 그 구간에서 보이지 않은 OPEN 결과는 해소로 닫는다.
     * 사유는 대문자 코드다({@link AssistantFindingScan#requireReason}).
     */
    public static AssistantFindingObservation incomplete(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, Instant coveredUntil, List<Item> items, String reason
    ) {
        return new AssistantFindingObservation(type, observedAt, windowStart, windowEnd, coveredUntil, items, AssistantFindingScan.requireReason(reason));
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
