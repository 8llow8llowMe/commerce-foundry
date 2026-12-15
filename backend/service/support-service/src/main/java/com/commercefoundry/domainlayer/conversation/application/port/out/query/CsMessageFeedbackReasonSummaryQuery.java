package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import java.time.Instant;
import java.util.Objects;

/** 운영자 피드백 사유별 집계의 작성 시각 반개구간 {@code [fromInclusive, toExclusive)}. 기간 상한은 두지 않는다. */
public record CsMessageFeedbackReasonSummaryQuery(Instant fromInclusive, Instant toExclusive) {

    public CsMessageFeedbackReasonSummaryQuery {
        Objects.requireNonNull(fromInclusive, "fromInclusive");
        Objects.requireNonNull(toExclusive, "toExclusive");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("Feedback period must have an earlier start than end");
        }
    }
}
