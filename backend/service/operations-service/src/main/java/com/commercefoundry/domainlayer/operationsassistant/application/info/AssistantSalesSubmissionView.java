package com.commercefoundry.domainlayer.operationsassistant.application.info;

/** 질문의 내부 접수 또는 활성 요청 대조 결과. */
public record AssistantSalesSubmissionView(Status status, Long activeJobId) {

    public enum Status {
        ACCEPTED,
        AWAITING_REGISTRATION_POLICY,
        SAME_ACTIVE_REQUEST,
        REQUEST_CONFLICT
    }
}
