package com.commercefoundry.domainlayer.settlementreconcile.application.info;

import java.time.LocalDate;
import java.util.List;

/**
 * 등록한 정산 재대사 작업들. 묶음 하나가 작업 하나이고 최신 묶음이 먼저다.
 *
 * @param jobs 묶음별 작업 (최신 먼저)
 * @param dayCount 요청 기간의 전체 일수 (시작 · 끝 포함)
 */
public record SettlementReconcileJobsInfo(List<Job> jobs, int dayCount) {

    public SettlementReconcileJobsInfo {
        jobs = List.copyOf(jobs);
    }

    /** 묶음 하나의 작업. 같은 묶음의 활성 작업이 있었으면 그 작업이다. */
    public record Job(long jobId, LocalDate from, LocalDate to) {
    }
}
