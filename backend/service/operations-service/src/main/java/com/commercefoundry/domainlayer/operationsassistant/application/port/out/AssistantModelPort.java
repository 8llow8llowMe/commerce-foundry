package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import java.util.List;

/** 운영 비서의 분류 및 검증된 근거 선택 경계. */
public interface AssistantModelPort {

    Tier classify(Task task, long jobId);

    List<String> selectFacts(Task task, Tier tier, List<Fact> facts, long jobId);

    enum Tier {
        ROUTINE, IMPORTANT, FINANCIAL
    }

    /** 요청 본문과 독립적으로 서버가 결정한다. */
    enum Task {
        SIMPLE_SUMMARY(Tier.ROUTINE),
        OPERATIONS_ANALYSIS(Tier.IMPORTANT),
        SUPPORT_DRAFT(Tier.IMPORTANT),
        NET_SALES(Tier.FINANCIAL);

        private final Tier expected;

        Task(Tier expected) {
            this.expected = expected;
        }

        public boolean matches(Tier tier) {
            return tier == expected;
        }
    }

    record Fact(String id, String value) {
    }

    final class Failure extends RuntimeException {

        private final Reason reason;
        private final boolean retryable;

        public Failure(Reason reason, boolean retryable) {
            super(reason.name());
            this.reason = reason;
            this.retryable = retryable;
        }

        public Reason reason() {
            return reason;
        }

        public boolean retryable() {
            return retryable;
        }

        public enum Reason {
            INVALID_CLASSIFICATION, INVALID_SELECTION, BUDGET_EXCEEDED, UNAVAILABLE, REJECTED
        }
    }
}
