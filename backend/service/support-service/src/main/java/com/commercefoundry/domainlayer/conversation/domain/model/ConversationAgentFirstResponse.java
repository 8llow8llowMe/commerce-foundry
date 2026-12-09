package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigInteger;
import java.util.Optional;

/** 접수 코호트의 첫 상담원 답변 관측과 측정 가능한 경과의 정확한 합계. */
public record ConversationAgentFirstResponse(long measuredCount, long unansweredCount, long inconsistentTimestampCount,
                                             BigInteger totalResponseMicros) {
    public long receivedCount() {
        return observedReplyCount() + unansweredCount;
    }

    public long observedReplyCount() {
        return measuredCount + inconsistentTimestampCount;
    }

    /** 경과 합계와 측정 표본 수로 평균을 나타내며, 소수 마이크로초의 표시 방식은 호출자가 결정한다. */
    public Optional<AverageMicros> averageMicros() {
        if (measuredCount == 0) {
            return Optional.empty();
        }
        return Optional.of(new AverageMicros(totalResponseMicros, measuredCount));
    }

    public record AverageMicros(BigInteger totalResponseMicros, long measuredCount) {
    }
}
