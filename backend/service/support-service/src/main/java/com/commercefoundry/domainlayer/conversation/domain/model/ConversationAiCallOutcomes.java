package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * operations 원장에서 관측한 한 호출일의 상담 AI 호출 분류별 건수 (#472). 실패율 분자는 {@code UNUSABLE · FAILED · TIMEOUT}, 분모는 분자에
 * {@code COMPLETED} 를 더한 값이다. {@code PENDING · NOT_SENT · ABANDONED} 는 분자 · 분모 밖에서 따로 센다.
 */
public record ConversationAiCallOutcomes(
    long completedCount,
    long unusableCount,
    long failedCount,
    long timeoutCount,
    long pendingCount,
    long notSentCount,
    long abandonedCount
) {
    public ConversationAiCallOutcomes {
        if (completedCount < 0 || unusableCount < 0 || failedCount < 0 || timeoutCount < 0 || pendingCount < 0 || notSentCount < 0
            || abandonedCount < 0) {
            throw new IllegalArgumentException("AI 호출 분류 건수는 음수일 수 없습니다.");
        }
        // 분자 · 분모 합이 long 을 넘지 않는지 생성 시점에 확인한다 — 넘으면 ArithmeticException 이다.
        Math.addExact(completedCount, Math.addExact(unusableCount, Math.addExact(failedCount, timeoutCount)));
    }

    public long failureCount() {
        return unusableCount + failedCount + timeoutCount;
    }

    public long eligibleCallCount() {
        return completedCount + failureCount();
    }

    /** 이관률과 같은 표현 — 0~1, 소수 넷째 자리 반올림(HALF_UP). 분모가 0이면 미산출({@code null})이며 0으로 꾸미지 않는다. */
    public BigDecimal failureRate() {
        long eligible = eligibleCallCount();
        return eligible == 0 ? null : BigDecimal.valueOf(failureCount()).divide(BigDecimal.valueOf(eligible), 4, RoundingMode.HALF_UP);
    }

    /** 정산이 남은 호출이 있으면 이후 관측에서 분자 · 분모가 바뀔 수 있다. */
    public boolean provisional() {
        return pendingCount > 0;
    }
}
