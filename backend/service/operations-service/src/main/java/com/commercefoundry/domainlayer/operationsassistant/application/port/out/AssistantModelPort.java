package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation;
import java.time.LocalDate;
import java.util.List;

/** 운영 비서의 분류 · 검증된 근거 선택 · 매출 문장 해석 경계. */
public interface AssistantModelPort {

    Tier classify(Task task, long jobId);

    List<String> selectFacts(Task task, Tier tier, List<Fact> facts, long jobId);

    /** 매출 문장을 정해진 집계 · 기간 · 통화로 옮긴다. 보내는 값은 질문과 기준일뿐이다. */
    AssistantSalesInquiryInterpretation interpretSalesQuestion(String question, LocalDate today, long jobId);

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
            INVALID_CLASSIFICATION, INVALID_SELECTION, INVALID_INTERPRETATION, BUDGET_EXCEEDED, UNAVAILABLE, REJECTED
        }
    }
}
