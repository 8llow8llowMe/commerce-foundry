package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 한 서울 날짜의 상담 AI 응답 실패 관측 (#472). 상담 일별 스냅숏과 독립으로 조회 시점에 원장을 읽는다.
 * {@code outcomes} · {@code observedAt} 은 {@link Status#NO_ELIGIBLE_CALLS} · {@link Status#OBSERVED} 에서만 있다.
 */
public record ConversationAiResponse(Status status, ConversationAiCallOutcomes outcomes, Instant observedAt) {

    public enum Status {
        /** 서울 기준 다음 자정이 아직 지나지 않은 날 — 원장을 읽지 않는다. */
        DAY_OPEN,
        /** 원장 의존성 장애 또는 응답 계약 위반. */
        UNAVAILABLE,
        /** 실패율 분모가 0 — 비율은 미산출이다. */
        NO_ELIGIBLE_CALLS,
        OBSERVED
    }

    private static final ConversationAiResponse DAY_OPEN = new ConversationAiResponse(Status.DAY_OPEN, null, null);
    private static final ConversationAiResponse UNAVAILABLE = new ConversationAiResponse(Status.UNAVAILABLE, null, null);

    public ConversationAiResponse {
        Objects.requireNonNull(status, "status");
        boolean observed = status == Status.NO_ELIGIBLE_CALLS || status == Status.OBSERVED;
        if (observed != (outcomes != null) || observed != (observedAt != null)) {
            throw new IllegalArgumentException("관측 상태에만 건수와 관측 시각이 있습니다.");
        }
    }

    public static ConversationAiResponse dayOpen() {
        return DAY_OPEN;
    }

    public static ConversationAiResponse unavailable() {
        return UNAVAILABLE;
    }

    public static ConversationAiResponse observed(ConversationAiCallOutcomes outcomes, Instant observedAt) {
        var status = outcomes.eligibleCallCount() == 0 ? Status.NO_ELIGIBLE_CALLS : Status.OBSERVED;
        return new ConversationAiResponse(status, outcomes, observedAt);
    }
}
