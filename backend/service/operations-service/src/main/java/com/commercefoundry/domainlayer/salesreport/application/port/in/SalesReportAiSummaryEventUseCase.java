package com.commercefoundry.domainlayer.salesreport.application.port.in;

/** 매출 리포트를 만든 작업의 성공이 확정된 뒤 AI 요약 작업을 등록한다. */
public interface SalesReportAiSummaryEventUseCase {

    void registerAfterSuccess(long parentJobId);
}
