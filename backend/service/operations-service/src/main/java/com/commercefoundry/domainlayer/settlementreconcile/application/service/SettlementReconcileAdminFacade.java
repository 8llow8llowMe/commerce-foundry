package com.commercefoundry.domainlayer.settlementreconcile.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.presenter.SettlementReconcileAdminPresenter;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;
import com.commercefoundry.domainlayer.settlementreconcile.application.info.SettlementReconcileJobsInfo;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.in.SettlementReconcileAdminUseCase;
import com.commercefoundry.domainlayer.settlementreconcile.application.service.processor.SettlementReconcileRegistrationProcessor;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementReconcilePeriod;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 번의 요청은 한 트랜잭션이다 — 묶음 수만큼 작업을 등록하다 중간에 실패하면 앞서 등록한 작업도 함께 롤백되어 "90일 중 일부만 등록된" 상태가 남지 않는다.
 * 외부 I/O 가 없다(작업 · 실행 신호는 같은 DB 에 쓴다). 작업 엔진은 {@code JobRegistrationProcessor} 로만 부르고 돌려받은 domain({@code Job})만 읽는다(H8).
 * 감사는 트랜잭션 안에서 부르면 {@code AdminAuditLog} 가 커밋 뒤에 남기므로, 롤백되면 SUCCESS 가 아니라 FAILURE 로 남는다.
 */
@Service
@RequiredArgsConstructor
public class SettlementReconcileAdminFacade implements SettlementReconcileAdminUseCase {
    private final SettlementReconcileRegistrationProcessor registration;
    private final JobRegistrationProcessor jobRegistration;
    private final OperationsAdminAuditProcessor audit;
    private final SettlementReconcileAdminPresenter presenter;

    @Override
    @Transactional
    public SettlementReconcileJobsResponse register(SettlementReconcileRegisterCommand command) {
        boolean succeeded = false;
        try {
            SettlementReconcilePeriod period = registration.period(command);
            registration.requireEnabled();
            SettlementReconcileJobsInfo info = registerBatches(period, command.memberId());
            succeeded = true;
            return presenter.toResponse(info);
        } finally {
            audit.settlementReconcileRequested(command.memberId(), command.from(), command.to(), succeeded);
        }
    }

    /** 최신 묶음부터 하나씩 등록한다. 같은 묶음의 활성 작업이 있으면 엔진이 그 작업을 돌려준다. */
    private SettlementReconcileJobsInfo registerBatches(SettlementReconcilePeriod period, long memberId) {
        List<SettlementReconcileJobsInfo.Job> jobs = new ArrayList<>();
        for (SettlementReconcilePeriod batch : period.batches()) {
            var job = jobRegistration.register(registration.jobRequest(batch, memberId)).job();
            jobs.add(new SettlementReconcileJobsInfo.Job(job.id(), batch.from(), batch.to()));
        }
        return new SettlementReconcileJobsInfo(jobs, period.dayCount());
    }
}
