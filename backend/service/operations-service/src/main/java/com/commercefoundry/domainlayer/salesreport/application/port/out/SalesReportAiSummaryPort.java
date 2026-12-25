package com.commercefoundry.domainlayer.salesreport.application.port.out;

import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryCandidate;
import java.util.List;

/** 서버가 만든 후보 중 요약에 사용할 ID를 선택한다. 선택에 실패하면 빈 목록이다. */
public interface SalesReportAiSummaryPort {

    List<String> select(List<SalesReportSummaryCandidate> candidates, long jobId);
}
