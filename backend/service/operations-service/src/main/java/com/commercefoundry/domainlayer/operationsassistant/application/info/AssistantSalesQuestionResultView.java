package com.commercefoundry.domainlayer.operationsassistant.application.info;

import java.time.Instant;

/** 요청자에게 확인된 질문 작업 상태와 선택적인 원천 관측. */
public record AssistantSalesQuestionResultView(Status status, Instant retryScheduledAt, AssistantSalesAnswerView source) {

    public enum Status {
        QUEUED,
        RUNNING,
        RETRY_WAITING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        LEASE_EXPIRED
    }
}
