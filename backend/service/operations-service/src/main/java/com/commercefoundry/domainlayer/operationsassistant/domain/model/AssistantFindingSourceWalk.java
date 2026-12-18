package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * 원천 기준 시각 오름차순(같은 시각은 원천 아이디 오름차순) 쪽을 시각 커서로 이어 읽는 한 번의 탐지 스캔 (#224 P1-3).
 *
 * <p>원천 계약에는 포함 시작 시각 커서만 있다. 그래서 잘린 쪽의 다음 쪽은 그 쪽 마지막 기준 시각부터 다시 읽고(앞 쪽과 겹친다) 원천 아이디로 겹침을 걸러 낸다.
 * 잘린 쪽 전체가 한 기준 시각이면 같은 쪽이 다시 오므로, 그 시각만 덮는 {@code [t, t + 1µs)} 확인 조회로 묶음을 다 읽었는지 본다 — 다 읽었으면
 * {@code t + 1µs} 부터 잇고, 묶음이 한 쪽보다 크면 더 나아갈 수 없어 {@link #NO_PROGRESS} 로 멈춘다. 쪽 수 상한에 닿으면 {@link #MAX_PAGES} 로 멈춘다.
 * 멈춘 스캔은 잘린 관측이 된다 — 다만 오름차순 순회라 잘려도 {@code [창 시작, 멈춘 때의 nextFrom)} 은 끝까지 읽은 구간이므로 그 구간만 해소를 판정한다
 * ({@link #observation()} 의 {@code coveredUntil}). 그보다 뒤에서 보이지 않은 결과는 해소로 보지 않는다.
 *
 * <p>한 스캔 안에서만 쓰는 가변 객체다. 스레드 사이에 공유하지 않는다.
 */
public final class AssistantFindingSourceWalk {

    /** 한 기준 시각의 원천이 한 쪽보다 많아 시각 커서로 더 나아갈 수 없다. */
    public static final String NO_PROGRESS = "NO_PROGRESS";
    /** 쪽 수 상한에 닿았다. */
    public static final String MAX_PAGES = "MAX_PAGES";

    private static final Duration TICK = Duration.of(1, ChronoUnit.MICROS);

    private final AssistantFindingType type;
    private final Instant observedAt;
    private final Instant windowStart;
    private final Instant windowEnd;
    private final int pageSize;
    private final int maxPages;
    private final LinkedHashMap<Long, AssistantFindingObservation.Item> seen = new LinkedHashMap<>();
    private Instant nextFrom;
    private Instant nextCutoff;
    private boolean probing;
    private int pages;
    private boolean finished;
    private String stopReason;

    private AssistantFindingSourceWalk(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, int pageSize, int maxPages
    ) {
        this.type = type;
        this.observedAt = observedAt;
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
        this.nextFrom = windowStart;
        this.nextCutoff = windowEnd;
    }

    /**
     * 조회 창 {@code [관측 − 기준 − 조회 기간, 관측 − 기준)} 을 처음부터 읽는 스캔을 연다. 시각은 마이크로초로 자른다(원천 · 저장 정밀도).
     *
     * @param observedAt 원천을 읽기 시작한 로컬 시각
     * @param threshold 기준 시간(양수). 창 끝은 관측 − 기준이다
     * @param lookback 조회 기간(양수). 창 시작은 창 끝 − 조회 기간이다
     * @param pageSize 한 쪽의 원천 수(1 이상)
     * @param maxPages 쪽 수 상한(1 이상). 쪽 크기 × 쪽 수는 {@link AssistantFindingObservation#MAX_ITEMS} 이하다
     */
    public static AssistantFindingSourceWalk start(
        AssistantFindingType type, Instant observedAt, Duration threshold, Duration lookback, int pageSize, int maxPages
    ) {
        Objects.requireNonNull(type, "type");
        var at = AssistantFindingObservation.micros(observedAt, "observedAt");
        if (threshold == null || threshold.isNegative() || threshold.isZero() || lookback == null || lookback.isNegative() || lookback.isZero()) {
            throw new IllegalArgumentException("window");
        }
        if (pageSize < 1 || maxPages < 1 || (long) pageSize * maxPages > AssistantFindingObservation.MAX_ITEMS) {
            throw new IllegalArgumentException("pages");
        }
        var end = at.minus(threshold).truncatedTo(ChronoUnit.MICROS);
        var start = end.minus(lookback).truncatedTo(ChronoUnit.MICROS);
        if (start.isBefore(Instant.EPOCH) || !start.isBefore(end)) {
            throw new IllegalArgumentException("window");
        }
        return new AssistantFindingSourceWalk(type, at, start, end, pageSize, maxPages);
    }

    /**
     * 다음 쪽 조회 {@code [nextFrom, nextCutoff)} 의 결과 한 쪽을 반영한다.
     *
     * @param items 원천 행 전부(앞 쪽과 겹친 행 포함, 기준 시각 · 원천 아이디 오름차순, 쪽 크기 이하)
     * @param lastOccurredAt 원시 쪽의 마지막 기준 시각. 빈 쪽이면 null
     * @param truncated 원천이 쪽 크기에서 잘랐는가
     * @return 다음 쪽을 더 읽어야 하면 true. false 면 {@link #observation()} 으로 관측을 만든다
     */
    public boolean accept(List<AssistantFindingObservation.Item> items, Instant lastOccurredAt, boolean truncated) {
        if (finished) {
            throw new IllegalStateException("Assistant finding source walk is finished");
        }
        Objects.requireNonNull(items, "items");
        if (items.size() > pageSize) {
            throw new IllegalArgumentException("items");
        }
        int fresh = 0;
        AssistantFindingObservation.Item previous = null;
        for (var item : items) {
            Objects.requireNonNull(item, "item");
            if (item.occurredAt().isBefore(nextFrom) || !item.occurredAt().isBefore(nextCutoff)) {
                throw new IllegalArgumentException("Assistant finding source is outside the requested range");
            }
            if (previous != null && (item.occurredAt().isBefore(previous.occurredAt())
                || item.occurredAt().equals(previous.occurredAt()) && item.sourceId() <= previous.sourceId())) {
                throw new IllegalArgumentException("Assistant finding source page is not ordered");
            }
            previous = item;
            if (seen.putIfAbsent(item.sourceId(), item) == null) {
                fresh++;
            }
        }
        var last = previous == null ? null : previous.occurredAt();
        if (!Objects.equals(last, lastOccurredAt == null ? null : lastOccurredAt.truncatedTo(ChronoUnit.MICROS))) {
            throw new IllegalArgumentException("lastOccurredAt");
        }
        pages++;

        if (!truncated) {
            if (!probing) {
                return finish(null);
            }
            // 확인 조회가 잘리지 않았다 — 그 기준 시각의 묶음을 다 읽었으니 바로 다음 시각부터 잇는다.
            probing = false;
            nextFrom = nextCutoff;
            nextCutoff = windowEnd;
            if (!nextFrom.isBefore(windowEnd)) {
                return finish(null);
            }
        } else if (last == null || probing) {
            // 잘린 빈 쪽은 원천 계약 위반이고, 잘린 확인 조회는 한 시각의 묶음이 한 쪽보다 크다는 뜻이다.
            return finish(NO_PROGRESS);
        } else if (items.getFirst().occurredAt().equals(last)) {
            // 쪽 전체가 한 기준 시각이다 — 그 시각부터 다시 읽으면 같은 쪽이 온다. 그 시각만 확인한다.
            probing = true;
            nextFrom = last;
            nextCutoff = last.plus(TICK);
        } else if (fresh == 0) {
            return finish(NO_PROGRESS);
        } else {
            // 마지막 시각의 묶음이 쪽 경계에서 잘렸을 수 있어 그 시각부터 다시 읽는다(겹친 행은 아이디로 거른다).
            nextFrom = last;
        }
        if (pages >= maxPages) {
            return finish(MAX_PAGES);
        }
        return true;
    }

    /**
     * 끝난 순회의 관측. 본 원천 전부(원천 아이디마다 처음 본 행)를 담는다.
     *
     * <p>잘린 순회의 해소 판정 구간 끝({@code coveredUntil}, 제외)은 멈춘 때의 {@link #nextFrom()} 이다. 근거 — 원천은 기준 시각 · 아이디 오름차순이라
     * 한 쪽 {@code [from, cutoff)} 이 마지막 시각 {@code L} 에서 잘려도 {@code L} 보다 이른 행은 모두 그 쪽에 들어 있다. 그래서 각 쪽을 반영한 뒤의 nextFrom 은
     * "그보다 이른 시각은 창 시작부터 빠짐없이 읽었고, 그 시각 자체의 행은 아직 다 읽지 않았을 수 있는" 경계다:
     * <ul>
     *   <li>잘린 쪽 → nextFrom = L. L 의 묶음은 쪽 경계에서 잘렸을 수 있어 L 은 구간에 넣지 않는다.</li>
     *   <li>한 시각 쪽 → 확인 조회를 열며 nextFrom = L(아직 L 을 다 읽지 않음). 확인 조회가 잘리지 않으면 L 을 다 읽은 것이라 nextFrom = L + 1µs.</li>
     *   <li>확인 조회도 잘림 · 잘린 빈 쪽 · 새 행 없음({@link #NO_PROGRESS}) → nextFrom 을 옮기지 않으므로 앞 쪽까지의 경계가 그대로 남는다.</li>
     * </ul>
     * 완전 순회는 창 끝까지 읽었으므로 창 끝이다. 쪽 사이에 원천이 바뀌는 것은 완전 스캔과 같은 정도의 한계다(쪽마다 그 시점의 원천을 읽는다).
     */
    public AssistantFindingObservation observation() {
        if (!finished) {
            throw new IllegalStateException("Assistant finding source walk is not finished");
        }
        var items = List.copyOf(seen.values());
        var reason = stopReason;
        return reason == null
            ? AssistantFindingObservation.complete(type, observedAt, windowStart, windowEnd, items)
            : AssistantFindingObservation.incomplete(type, observedAt, windowStart, windowEnd, nextFrom, items, reason);
    }

    private boolean finish(String reason) {
        finished = true;
        stopReason = reason;
        return false;
    }

    public AssistantFindingType type() {
        return type;
    }

    public Instant observedAt() {
        return observedAt;
    }

    public Instant windowStart() {
        return windowStart;
    }

    public Instant windowEnd() {
        return windowEnd;
    }

    public Instant nextFrom() {
        return nextFrom;
    }

    public Instant nextCutoff() {
        return nextCutoff;
    }

    public int pageSize() {
        return pageSize;
    }

    public int pages() {
        return pages;
    }

    public boolean finished() {
        return finished;
    }
}
