package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportObservationRepository;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportObservationRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SalesReportObservationRepositoryAdapter implements SalesReportObservationRepositoryPort {

    private static final Limit LATEST_ONLY = Limit.of(1);

    private final SalesReportObservationRepository repository;

    @Override
    public Optional<SnapshotQueryResult> findLatestScheduledSnapshot(SalesReportPeriod period) {
        return repository.findScheduledSnapshots(SalesReport.Source.SCHEDULED, period.type(), period.startDate(), period.endDate(), LATEST_ONLY).stream()
            .findFirst()
            .map(row -> new SnapshotQueryResult(row.getReportId(), row.getJobId()));
    }
}
