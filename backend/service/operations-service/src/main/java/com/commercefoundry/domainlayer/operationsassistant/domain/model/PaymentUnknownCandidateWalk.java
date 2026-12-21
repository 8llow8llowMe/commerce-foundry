package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.function.Function;

/** 결과 미확정 결제 창을 (승인 요청 시작 시각, 결제 아이디) 순서로 읽는 한 번의 스캔. */
public final class PaymentUnknownCandidateWalk {

    private final Instant observedAt;
    private final Instant windowStart;
    private final Instant windowEnd;
    private final int pageSize;
    private final int maxPages;
    private final LinkedHashMap<Long, PaymentUnknownCandidate> seen = new LinkedHashMap<>();
    private Cursor after;
    private int pages;
    private boolean finished;
    private boolean truncated;

    private PaymentUnknownCandidateWalk(Instant observedAt, Instant windowStart, Instant windowEnd, int pageSize, int maxPages) {
        this.observedAt = observedAt;
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
    }

    public static PaymentUnknownCandidateWalk start(Instant observedAt, Duration windowLag, Duration lookback, int pageSize, int maxPages) {
        var at = AssistantFindingObservation.micros(observedAt, "observedAt");
        var end = at.minus(windowLag).truncatedTo(ChronoUnit.MICROS);
        var start = end.minus(lookback).truncatedTo(ChronoUnit.MICROS);
        if (start.isBefore(Instant.EPOCH) || !start.isBefore(end) || !end.isBefore(at)) {
            throw new IllegalArgumentException("window");
        }
        if (pageSize < 1 || maxPages < 1 || (long) pageSize * maxPages > AssistantFindingObservation.MAX_ITEMS) {
            throw new IllegalArgumentException("pages");
        }
        return new PaymentUnknownCandidateWalk(at, start, end, pageSize, maxPages);
    }

    /** 원천 마지막 행이 커서를 움직인다. 같은 결제가 새 시각으로 다시 오면 처음 본 판정만 반영한다. */
    public boolean accept(PaymentUnknownCandidatePage page) {
        if (finished) {
            throw new IllegalStateException("Payment unknown candidate walk is finished");
        }
        page.validate(windowStart, windowEnd, pageSize, after);
        for (var candidate : page.candidates()) {
            seen.putIfAbsent(candidate.paymentId(), candidate);
        }
        if (!page.candidates().isEmpty()) {
            after = page.candidates().getLast().cursor();
        }
        pages++;
        truncated = page.truncated();
        finished = !truncated || pages >= maxPages;
        return !finished;
    }

    public AssistantFindingObservation observation(Function<PaymentUnknownCandidate, Optional<AssistantFindingObservation.Item>> finding) {
        if (!finished) {
            throw new IllegalStateException("Payment unknown candidate walk is not finished");
        }
        var items = seen.values().stream().map(finding).flatMap(Optional::stream).toList();
        var type = AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
        if (!truncated) {
            return AssistantFindingObservation.complete(type, observedAt, windowStart, windowEnd, items);
        }
        // 마지막 시각의 나머지 결제가 다음 쪽에 있을 수 있으므로 그 시각 자체는 해소 판정에서 제외한다.
        return AssistantFindingObservation.incomplete(type, observedAt, windowStart, windowEnd, after.approvalStartedAt(), items,
            AssistantFindingSourceWalk.MAX_PAGES);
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

    public int pageSize() {
        return pageSize;
    }

    public Cursor after() {
        return after;
    }

    public int pages() {
        return pages;
    }
}
