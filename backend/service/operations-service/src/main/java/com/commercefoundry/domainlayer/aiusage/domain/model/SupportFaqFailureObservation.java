package com.commercefoundry.domainlayer.aiusage.domain.model;

import java.util.Optional;

/** 관측 기준에서 본 보존 원장의 상담 호출 분류별 건수. */
public record SupportFaqFailureObservation(long completedCount, long unusableCount, long failedCount, long timeoutCount,
                                           long notSentCount, long pendingCount, long abandonedCount) {

    /** 관측 가능한 분모에 대해 실패 분자와 분모의 정확한 정수 값을 제공한다. */
    public Optional<FailureCounts> failureCounts() {
        long failures = unusableCount + failedCount + timeoutCount;
        long eligibleCalls = completedCount + failures;
        return eligibleCalls == 0 ? Optional.empty() : Optional.of(new FailureCounts(failures, eligibleCalls));
    }

    public record FailureCounts(long failureCount, long eligibleCallCount) {
    }
}
