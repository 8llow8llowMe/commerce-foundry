package com.commercefoundry.domainlayer.job.domain.model;

/** 관측용 시스템 작업 기록. 상태와 판정에 필요한 저장 결과만 제공한다. */
public record JobSystemObservation(long jobId, JobStatus status, String errorCode, String errorMessage, String resultJson) {
}
