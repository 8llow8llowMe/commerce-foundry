package com.commercefoundry.domainlayer.salesreport.application.port.out;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.util.Optional;

/** 기간 관측에 필요한 리포트 저장 근거만 읽는다. */
public interface SalesReportObservationRepositoryPort {

    Optional<SnapshotQueryResult> findLatestScheduledSnapshot(SalesReportPeriod period);

    record SnapshotQueryResult(long reportId, Long jobId) {
    }
}
