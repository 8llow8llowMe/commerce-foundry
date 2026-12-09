package com.commercefoundry.domainlayer.job.domain.model;

/** 시스템 작업의 저장 상태를 바탕으로 읽는 실행 상태. */
public enum JobSystemExecutionStatus {
    QUEUED,
    RETRY_WAITING,
    RUNNING,
    FAILED,
    SUCCEEDED,
    CANCELLED;

    public static JobSystemExecutionStatus from(JobStatus status, boolean hasError) {
        return switch (status) {
            case QUEUED -> hasError ? RETRY_WAITING : QUEUED;
            case RUNNING -> RUNNING;
            case FAILED -> FAILED;
            case SUCCEEDED -> SUCCEEDED;
            case CANCELLED -> CANCELLED;
        };
    }
}
