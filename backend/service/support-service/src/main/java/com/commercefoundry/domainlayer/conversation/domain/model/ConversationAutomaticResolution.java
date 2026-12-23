package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 한 서울 날짜(첫 종료 시각)에 귀속하는 AI 자동 해결 관측 (#1783). 상담 일별 스냅숏과 독립으로 조회 시점에 읽고 저장하지 않는다.
 * {@code observationDays} 는 {@link Status#DISABLED} 밖에서, {@code counts} 는 {@link Status#NO_ELIGIBLE_TERMINALS} · {@link Status#OBSERVED} 에서만 있다.
 */
public record ConversationAutomaticResolution(Status status, Integer observationDays, ConversationAutomaticResolutionCounts counts) {

    public enum Status {
        /** 근거 기록 시작일 설정이 없어 관측하지 않았다. */
        DISABLED,
        /** 고객 해결 확인을 기록하기 전의 날짜라 비율을 만들 수 없다. */
        BEFORE_EVIDENCE,
        /** 그 날짜의 다음 자정 + N일이 조회 시각보다 늦어 관측 창이 다 끝나지 않았다. */
        OBSERVING,
        /** 관측이 끝난 종료가 없다 — 비율은 미산출이며 0으로 꾸미지 않는다. */
        NO_ELIGIBLE_TERMINALS,
        OBSERVED
    }

    private static final ConversationAutomaticResolution DISABLED = new ConversationAutomaticResolution(Status.DISABLED, null, null);

    public ConversationAutomaticResolution {
        Objects.requireNonNull(status, "status");
        boolean observed = status == Status.NO_ELIGIBLE_TERMINALS || status == Status.OBSERVED;
        if ((status == Status.DISABLED) != (observationDays == null) || observed != (counts != null)
            || observed && (counts.maturedTerminalCount() == 0) != (status == Status.NO_ELIGIBLE_TERMINALS)) {
            throw new IllegalArgumentException("자동 해결 관측 상태와 칸이 맞지 않습니다.");
        }
    }

    public static ConversationAutomaticResolution disabled() {
        return DISABLED;
    }

    public static ConversationAutomaticResolution beforeEvidence(int observationDays) {
        return new ConversationAutomaticResolution(Status.BEFORE_EVIDENCE, observationDays, null);
    }

    public static ConversationAutomaticResolution observing(int observationDays) {
        return new ConversationAutomaticResolution(Status.OBSERVING, observationDays, null);
    }

    public static ConversationAutomaticResolution observed(int observationDays, ConversationAutomaticResolutionCounts counts) {
        var status = counts.maturedTerminalCount() == 0 ? Status.NO_ELIGIBLE_TERMINALS : Status.OBSERVED;
        return new ConversationAutomaticResolution(status, observationDays, counts);
    }

    /** {@link Status#OBSERVED} 에서만 값이 있고 그 밖에는 {@code null} 이다. */
    public BigDecimal rate() {
        return counts == null ? null : counts.rate();
    }
}
