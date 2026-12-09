package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigInteger;
import java.util.Optional;

/** 접수 대화의 첫 답변 관측과 측정된 마이크로초 합계. */
public record ConversationFirstResponseTiming(long measuredCount, long unansweredCount, long inconsistentTimestampCount,
                                              BigInteger totalResponseMicros) {
    public long observedReplyCount() {
        return measuredCount + inconsistentTimestampCount;
    }

    public long receivedCount() {
        return observedReplyCount() + unansweredCount;
    }

    public Optional<AverageMicros> averageMicros() {
        return measuredCount == 0 ? Optional.empty() : Optional.of(new AverageMicros(totalResponseMicros, measuredCount));
    }

    public record AverageMicros(BigInteger totalResponseMicros, long measuredCount) {
    }
}
