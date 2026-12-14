package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import java.time.Instant;
import java.util.Objects;

/**
 * PostgreSQL에 저장 가능한 시각 범위에서 피드백을 반개구간으로 조회한다.
 * 다음 페이지에도 같은 기간을 사용한다.
 */
public record CsMessageFeedbackImprovementQuery(Instant fromInclusive, Instant toExclusive, int size, Cursor after) {

    public static final int MAX_PAGE_SIZE = 100;

    public CsMessageFeedbackImprovementQuery {
        Objects.requireNonNull(fromInclusive, "fromInclusive");
        Objects.requireNonNull(toExclusive, "toExclusive");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("Feedback period must have an earlier start than end");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Feedback page size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (after != null && (after.createdAt().isBefore(fromInclusive) || !after.createdAt().isBefore(toExclusive))) {
            throw new IllegalArgumentException("Feedback cursor must be within the period");
        }
    }

    /** 마지막으로 반환한 행의 저장 작성 시각과 아이디. 첫 페이지는 커서를 생략한다. */
    public record Cursor(Instant createdAt, long id) {
        public Cursor {
            Objects.requireNonNull(createdAt, "createdAt");
            if (createdAt.getNano() % 1_000 != 0 || id <= 0) {
                throw new IllegalArgumentException("Feedback cursor requires a microsecond timestamp and positive id");
            }
        }
    }
}
