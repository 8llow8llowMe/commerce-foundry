package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 원천 아이디 오름차순 keyset 쪽을 이어 읽는 한 번의 탐지 스캔 (#224 P3-2 — 첫 사용처는 반복 취소 회원).
 *
 * <p>{@link AssistantFindingSourceWalk} 와 달리 쪽 순서가 기준 시각이 아니라 원천 아이디다. 창(기준 시각 범위)은 쪽마다 같고,
 * 다음 쪽은 앞 쪽 마지막 원천 아이디 뒤({@code afterSourceId})부터다. 원천 아이디가 엄격히 늘어나야 하므로 겹침 · 진행 없음이 생기지 않는다.
 *
 * <p><b>해소 판정</b> — 끝까지 읽은(마지막 쪽이 잘리지 않은) 순회만 완전 관측이다. 쪽 수 상한에 닿아 멈추면 {@link AssistantFindingSourceWalk#MAX_PAGES}
 * 로 잘린 관측이 되고 {@code coveredUntil = windowStart}({@link AssistantFindingObservation#incomplete(AssistantFindingType, Instant, Instant, Instant, List, String)})
 * 라 아무것도 해소하지 않는다 — 회원 아이디 순서로 멈춘 자리는 기준 시각 축의 경계가 아니어서, 시각 축의 {@code coveredUntil} 로 "여기까지 빠짐없이 읽었다"를
 * 말할 수 없기 때문이다. 창보다 이른 기준 시각의 OPEN 결과의 만료(EXPIRED)는 저장 경계의 시각 규칙 그대로다.
 *
 * <p>한 스캔 안에서만 쓰는 가변 객체다. 스레드 사이에 공유하지 않는다.
 */
public final class AssistantFindingKeysetWalk {

    private final AssistantFindingType type;
    private final Instant observedAt;
    private final Instant windowStart;
    private final Instant windowEnd;
    private final int pageSize;
    private final int maxPages;
    private final List<AssistantFindingObservation.Item> items = new ArrayList<>();
    private long afterSourceId;
    private int pages;
    private boolean finished;
    private String stopReason;

    private AssistantFindingKeysetWalk(
        AssistantFindingType type, Instant observedAt, Instant windowStart, Instant windowEnd, int pageSize, int maxPages
    ) {
        this.type = type;
        this.observedAt = observedAt;
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
    }

    /**
     * 조회 창 {@code [관측 − 창 길이, 관측 − 창 지연)} 을 첫 원천 아이디부터 읽는 스캔을 연다. 시각은 마이크로초로 자른다(원천 · 저장 정밀도).
     *
     * @param observedAt 원천을 읽기 시작한 로컬 시각
     * @param windowLag 창 끝을 관측 시각보다 앞당기는 양(양수)
     * @param window 창 시작을 관측 시각에서 거슬러 오르는 양(창 지연보다 길게)
     * @param pageSize 한 쪽의 원천 수(1 이상)
     * @param maxPages 쪽 수 상한(1 이상). 쪽 크기 × 쪽 수는 {@link AssistantFindingObservation#MAX_ITEMS} 이하다
     */
    public static AssistantFindingKeysetWalk start(
        AssistantFindingType type, Instant observedAt, Duration windowLag, Duration window, int pageSize, int maxPages
    ) {
        Objects.requireNonNull(type, "type");
        var at = AssistantFindingObservation.micros(observedAt, "observedAt");
        if (windowLag == null || windowLag.isNegative() || windowLag.isZero() || window == null || window.compareTo(windowLag) <= 0) {
            throw new IllegalArgumentException("window");
        }
        if (pageSize < 1 || maxPages < 1 || (long) pageSize * maxPages > AssistantFindingObservation.MAX_ITEMS) {
            throw new IllegalArgumentException("pages");
        }
        var end = at.minus(windowLag).truncatedTo(ChronoUnit.MICROS);
        var start = at.minus(window).truncatedTo(ChronoUnit.MICROS);
        if (start.isBefore(Instant.EPOCH) || !start.isBefore(end)) {
            throw new IllegalArgumentException("window");
        }
        return new AssistantFindingKeysetWalk(type, at, start, end, pageSize, maxPages);
    }

    /**
     * 다음 쪽(창 전체, {@link #afterSourceId()} 뒤) 한 쪽을 반영한다.
     *
     * @param page 원천 행(원천 아이디 엄격한 오름차순, 모두 {@link #afterSourceId()} 보다 큼, 기준 시각은 창 안, 쪽 크기 이하)
     * @param truncated 이 쪽 뒤에 더 있는가. 참이면 행 수가 정확히 쪽 크기다
     * @return 다음 쪽을 더 읽어야 하면 true. false 면 {@link #observation()} 으로 관측을 만든다
     */
    public boolean accept(List<AssistantFindingObservation.Item> page, boolean truncated) {
        if (finished) {
            throw new IllegalStateException("Assistant finding keyset walk is finished");
        }
        Objects.requireNonNull(page, "page");
        if (page.size() > pageSize || truncated && page.size() != pageSize) {
            throw new IllegalArgumentException("page");
        }
        long previous = afterSourceId;
        for (var item : page) {
            Objects.requireNonNull(item, "item");
            if (item.sourceId() <= previous) {
                throw new IllegalArgumentException("Assistant finding source page is not ordered after the cursor");
            }
            if (item.occurredAt().isBefore(windowStart) || !item.occurredAt().isBefore(windowEnd)) {
                throw new IllegalArgumentException("Assistant finding source is outside the window");
            }
            previous = item.sourceId();
        }
        items.addAll(page);
        afterSourceId = previous;
        pages++;
        if (!truncated) {
            return finish(null);
        }
        if (pages >= maxPages) {
            return finish(AssistantFindingSourceWalk.MAX_PAGES);
        }
        return true;
    }

    /** 끝난 순회의 관측. 끝까지 읽었으면 완전 관측, 쪽 수 상한이면 해소를 판정하지 않는 잘린 관측이다. */
    public AssistantFindingObservation observation() {
        if (!finished) {
            throw new IllegalStateException("Assistant finding keyset walk is not finished");
        }
        return stopReason == null
            ? AssistantFindingObservation.complete(type, observedAt, windowStart, windowEnd, items)
            : AssistantFindingObservation.incomplete(type, observedAt, windowStart, windowEnd, items, stopReason);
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

    /** 다음 쪽 커서 — 이 아이디보다 큰 원천부터 읽는다. 첫 쪽은 0. */
    public long afterSourceId() {
        return afterSourceId;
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
