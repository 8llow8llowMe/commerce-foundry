package com.commercefoundry.domainlayer.contributionmargin.application.model;

import java.util.Objects;

/**
 * 리포트 작업의 실행 한 번. 코호트 증거를 고정할 때 저장된 작업 행과 대조해 이 실행이 아직 주인인지 확인한다.
 *
 * @param checkpoint 취소·lease 상실·실행 시간 초과 신호를 받았으면 작업 엔진의 중단 예외를 던진다
 */
public record ContributionMarginReportAttempt(long jobId, String workerId, int number, String payloadJson, Runnable checkpoint) {

    public ContributionMarginReportAttempt {
        Objects.requireNonNull(workerId, "workerId");
        Objects.requireNonNull(payloadJson, "payloadJson");
        Objects.requireNonNull(checkpoint, "checkpoint");
    }

    @Override
    public String toString() {
        return "ContributionMarginReportAttempt[jobId=%d, number=%d]".formatted(jobId, number);
    }
}
