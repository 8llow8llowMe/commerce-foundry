package com.commercefoundry.domainlayer.settlementreconcile.application.port.in;

import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;

public interface SettlementReconcileAdminUseCase {

    /** 기간을 7일 이하 묶음으로 나눠 정산 대사 작업을 등록한다. 진행 · 결과는 어드민 작업 API 로 본다. */
    SettlementReconcileJobsResponse register(SettlementReconcileRegisterCommand command);
}
