package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 원천 행 중 원천 규칙이 고른 행만 탐지 항목이 되는 순회 (#224 P2 — 첫 사용처는 미처리 반품).
 *
 * <p>쪽 이음 · 겹침 · 확인 조회 · 중단 판정은 {@link AssistantFindingSourceWalk} 에 그대로 맡기고 원천 행 전부로 한다 — 기준 시간이 안 된 행을
 * 빼고 넘기면 커서(쪽 마지막 기준 시각)와 진행 판정이 틀어진다. 관측에는 원천 아이디마다 처음 본 행이 탐지 항목이었던 것만 싣는다.
 * 고르지 않은 행(아직 기준 전)은 이번 스캔의 탐지 결과가 아니므로, 완전 스캔이면 그 원천의 OPEN 결과는 다른 보이지 않은 결과처럼 해소된다.
 *
 * <p>한 스캔 안에서만 쓰는 가변 객체다. 스레드 사이에 공유하지 않는다.
 */
public final class AssistantFindingFilteredWalk {

    private final AssistantFindingSourceWalk walk;
    private final Set<Long> seen = new HashSet<>();
    private final Map<Long, AssistantFindingObservation.Item> findings = new HashMap<>();

    private AssistantFindingFilteredWalk(AssistantFindingSourceWalk walk) {
        this.walk = walk;
    }

    /**
     * 조회 창 {@code [관측 − 창 지연 − 조회 기간, 관측 − 창 지연)} 을 처음부터 읽는 스캔을 연다({@link AssistantFindingSourceWalk#start} 와 같은 검증).
     *
     * @param windowLag 창 끝을 관측 시각보다 앞당기는 양(양수). 행마다 다른 기준 시간은 원천 규칙이 행을 고를 때 본다
     */
    public static AssistantFindingFilteredWalk start(
        AssistantFindingType type, Instant observedAt, Duration windowLag, Duration lookback, int pageSize, int maxPages
    ) {
        return new AssistantFindingFilteredWalk(AssistantFindingSourceWalk.start(type, observedAt, windowLag, lookback, pageSize, maxPages));
    }

    /**
     * 다음 쪽 조회 {@code [nextFrom, nextCutoff)} 의 원천 행 전부를 반영한다.
     *
     * @param rows 원천 행 전부(앞 쪽과 겹친 행 포함, 기준 시각 · 원천 아이디 오름차순, 쪽 크기 이하)
     * @param lastOccurredAt 원시 쪽의 마지막 기준 시각. 빈 쪽이면 null
     * @param truncated 원천이 쪽 크기에서 잘랐는가
     * @return 다음 쪽을 더 읽어야 하면 true
     */
    public boolean accept(List<Row> rows, Instant lastOccurredAt, boolean truncated) {
        Objects.requireNonNull(rows, "rows");
        var cursorItems = rows.stream().map(Row::cursorItem).toList();
        // 범위 · 정렬 · 쪽 크기 · 마지막 시각 검증과 진행 판정은 원시 순회가 한다 — 통과한 쪽만 아래에서 기록한다.
        boolean more = walk.accept(cursorItems, lastOccurredAt, truncated);
        for (var row : rows) {
            if (seen.add(row.sourceId()) && row.finding() != null) {
                findings.put(row.sourceId(), row.finding());
            }
        }
        return more;
    }

    /** 끝난 순회의 관측. 원시 순회의 창 · 완전성은 그대로 두고 항목만 고른 행으로 좁힌다. */
    public AssistantFindingObservation observation() {
        var raw = walk.observation();
        var items = raw.items().stream().map(item -> findings.get(item.sourceId())).filter(Objects::nonNull).toList();
        // 해소 판정 구간(coveredUntil)은 원래 순회의 것을 그대로 쓴다 — 기준 전 행도 순회가 읽은 행이라 구간을 줄이지 않는다.
        return new AssistantFindingObservation(raw.type(), raw.observedAt(), raw.windowStart(), raw.windowEnd(), raw.coveredUntil(), items,
            raw.incompleteReason());
    }

    public AssistantFindingType type() {
        return walk.type();
    }

    public Instant observedAt() {
        return walk.observedAt();
    }

    public Instant windowStart() {
        return walk.windowStart();
    }

    public Instant windowEnd() {
        return walk.windowEnd();
    }

    public Instant nextFrom() {
        return walk.nextFrom();
    }

    public Instant nextCutoff() {
        return walk.nextCutoff();
    }

    public int pageSize() {
        return walk.pageSize();
    }

    public int pages() {
        return walk.pages();
    }

    public boolean finished() {
        return walk.finished();
    }

    /**
     * 원천 행 하나.
     *
     * @param finding 지금 탐지 항목이면 그 항목(원천 아이디 · 기준 시각이 같아야 한다). 아직 기준 전이면 null — 커서 · 겹침 판정에만 쓴다
     */
    public record Row(long sourceId, Instant occurredAt, AssistantFindingObservation.Item finding) {

        public Row {
            if (sourceId <= 0) {
                throw new IllegalArgumentException("sourceId");
            }
            occurredAt = AssistantFindingObservation.micros(occurredAt, "occurredAt");
            if (finding != null && (finding.sourceId() != sourceId || !finding.occurredAt().equals(occurredAt))) {
                throw new IllegalArgumentException("finding");
            }
        }

        public static Row of(AssistantFindingObservation.Item finding) {
            Objects.requireNonNull(finding, "finding");
            return new Row(finding.sourceId(), finding.occurredAt(), finding);
        }

        public static Row notYetDue(long sourceId, Instant occurredAt) {
            return new Row(sourceId, occurredAt, null);
        }

        /** 원시 순회에 넘기는 행. 고르지 않은 행의 단계 · 심각도는 관측에 실리지 않는 자리 표시다. */
        private AssistantFindingObservation.Item cursorItem() {
            return finding != null ? finding : new AssistantFindingObservation.Item(sourceId, occurredAt, 1, AssistantFinding.Severity.INFO);
        }
    }
}
