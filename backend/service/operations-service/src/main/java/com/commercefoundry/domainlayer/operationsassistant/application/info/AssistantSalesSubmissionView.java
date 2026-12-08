package com.commercefoundry.domainlayer.operationsassistant.application.info;

/** 활성 작업에 대한 관측 결과. 최초 접수는 별도의 등록 정책으로 결정한다. */
public record AssistantSalesSubmissionView(Status status, Long activeJobId) {

    public enum Status {
        AWAITING_REGISTRATION_POLICY,
        SAME_ACTIVE_REQUEST,
        REQUEST_CONFLICT
    }
}
