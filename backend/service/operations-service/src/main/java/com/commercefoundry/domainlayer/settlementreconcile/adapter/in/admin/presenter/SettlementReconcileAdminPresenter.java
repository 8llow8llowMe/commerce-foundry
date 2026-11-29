package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.application.info.SettlementReconcileJobsInfo;
import org.springframework.stereotype.Component;

@Component
public class SettlementReconcileAdminPresenter {

    /** 작업 식별자 {@code long → String} 은 여기서만 한다. */
    public SettlementReconcileJobsResponse toResponse(SettlementReconcileJobsInfo info) {
        var jobs = info.jobs().stream()
            .map(job -> new SettlementReconcileJobsResponse.Job(Long.toString(job.jobId()), job.from(), job.to()))
            .toList();
        return new SettlementReconcileJobsResponse(jobs, info.dayCount());
    }
}
