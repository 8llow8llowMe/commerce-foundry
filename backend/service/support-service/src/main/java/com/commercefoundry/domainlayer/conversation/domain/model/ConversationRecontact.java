package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 한 서울 날짜(원 대화의 첫 종료 시각)에 귀속하는 재문의 관측 (#472). 상담 일별 스냅숏과 독립으로 조회 시점에 읽고 저장하지 않는다.
 * {@code observationDays} 는 {@link Status#DISABLED} 밖에서, {@code counts} 는 {@link Status#NO_ELIGIBLE_TERMINALS} · {@link Status#OBSERVED} 에서만 있다.
 */
public record ConversationRecontact(Status status, Integer observationDays, ConversationRecontactCounts counts) {

    public enum Status {
        /** 설정이 꺼져 있어 관측하지 않았다. */
        DISABLED,
        /** 그 날짜의 다음 자정 + N일이 조회 시각보다 늦어 관측 창이 다 끝나지 않았다. */
        OBSERVING,
        /** 관측 적격 종료가 없다 — 비율은 미산출이며 0으로 꾸미지 않는다. */
        NO_ELIGIBLE_TERMINALS,
        OBSERVED
    }

    private static final ConversationRecontact DISABLED = new ConversationRecontact(Status.DISABLED, null, null);

    public ConversationRecontact {
        Objects.requireNonNull(status, "status");
        boolean observed = status == Status.NO_ELIGIBLE_TERMINALS || status == Status.OBSERVED;
        if ((status == Status.DISABLED) != (observationDays == null) || observed != (counts != null)
            || observed && (counts.eligibleTerminalCount() == 0) != (status == Status.NO_ELIGIBLE_TERMINALS)) {
            throw new IllegalArgumentException("재문의 관측 상태와 칸이 맞지 않습니다.");
        }
    }

    public static ConversationRecontact disabled() {
        return DISABLED;
    }

    public static ConversationRecontact observing(int observationDays) {
        return new ConversationRecontact(Status.OBSERVING, observationDays, null);
    }

    public static ConversationRecontact observed(int observationDays, ConversationRecontactCounts counts) {
        var status = counts.eligibleTerminalCount() == 0 ? Status.NO_ELIGIBLE_TERMINALS : Status.OBSERVED;
        return new ConversationRecontact(status, observationDays, counts);
    }

    /** {@link Status#OBSERVED} 에서만 0~1 비율(소수 넷째 자리 HALF_UP)이고 그 밖에는 {@code null} 이다. */
    public BigDecimal rate() {
        return status == Status.OBSERVED ? counts.recontactRate().map(ConversationRecontactRate::toDecimal).orElseThrow() : null;
    }
}
