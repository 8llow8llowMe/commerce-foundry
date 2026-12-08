package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** 관측에 사용하는 읽기 전용 프로젝션. 리포트 JSON을 읽지 않는다. */
public interface SalesReportObservationRepository extends Repository<SalesReportEntity, Long> {

    @Query("""
        select r.id as reportId, r.jobId as jobId
        from SalesReportEntity r
        where r.generationSource = :source and r.periodType = :periodType and r.startDate = :startDate and r.endDate = :endDate
        order by r.id desc
        """)
    List<SnapshotProjection> findScheduledSnapshots(SalesReport.Source source, SalesReportPeriod.Type periodType, LocalDate startDate, LocalDate endDate, Limit limit);

    interface SnapshotProjection {

        long getReportId();

        Long getJobId();
    }
}
