package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportAdminResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportObservationInfo;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/** 매출 리포트 Info → 어드민 응답. 식별자는 여기서 문자열이 된다. */
@Component
public class SalesReportAdminPresenter {

    public SalesReportAdminResponse.Accepted accepted(long jobId, SalesReportPeriod period) {
        return new SalesReportAdminResponse.Accepted(Long.toString(jobId), period.type().toMetadata(), period.startDate(), period.endDate());
    }

    public SalesReportObservationResponse toObservationResponse(SalesReportObservationInfo info) {
        var period = info.period();
        return new SalesReportObservationResponse(period.type().toMetadata(), period.startDate(), period.endDate(), info.status().toMetadata(),
            asId(info.reportId()), asId(info.jobId()), info.sourceFailureDate());
    }

    /** 페이지 정보(전체 건수 포함)는 그대로 두고 항목만 바꾼다. */
    public PageResponse<SalesReportAdminItem> toPageResponse(Page<SalesReportInfo> reports) {
        return PageResponse.of(reports).map(this::toItem);
    }

    public SalesReportAdminResponse toResponse(SalesReportInfo report, List<String> summaryLines) {
        var aiSummary = summaryLines.isEmpty() ? null : new SalesReportAdminResponse.AiSummary(summaryLines);
        return new SalesReportAdminResponse(Long.toString(report.reportId()), report.periodType().toMetadata(), report.startDate(), report.endDate(),
            report.source().toMetadata(), jobIdOf(report), report.definitionVersion(), report.generatedAt(), report.notices(), report.result(), aiSummary);
    }

    private SalesReportAdminItem toItem(SalesReportInfo report) {
        return new SalesReportAdminItem(Long.toString(report.reportId()), report.periodType().toMetadata(), report.startDate(), report.endDate(),
            report.source().toMetadata(), jobIdOf(report), report.definitionVersion(), report.generatedAt());
    }

    private static String jobIdOf(SalesReportInfo report) {
        return asId(report.jobId());
    }

    private static String asId(Long id) {
        return id == null ? null : Long.toString(id);
    }
}
