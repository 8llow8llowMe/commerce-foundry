package com.commercefoundry.domainlayer.salesreport.application.info;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

public record SalesReportObservationInfo(SalesReportPeriod period, Status status, Long reportId, Long jobId, LocalDate sourceFailureDate) {

    @Getter
    @RequiredArgsConstructor
    public enum Status implements CodeNameDescribable {

        GENERATED("생성됨", "해당 기간의 정기 매출 리포트가 저장되었습니다."),
        SOURCE_UNAVAILABLE("원천 조회 실패 기록", "해당 기간의 일별 집계 원천 조회 실패가 기록되어 있으며 그 날짜의 이후 성공 기록이 확인되지 않습니다."),
        IN_PROGRESS("진행 중", "해당 기간의 날짜 고정 정기 생성 작업이 대기 또는 실행 중입니다."),
        FINISHED_WITHOUT_REPORT("리포트 없이 작업 종료", "해당 기간의 날짜 고정 정기 생성 작업이 끝났고 정기 리포트가 저장되어 있지 않습니다."),
        NOT_RUN("정기 생성 기록 없음", "해당 기간의 날짜 고정 정기 생성 작업과 정기 리포트가 저장되어 있지 않습니다.");

        private final String displayName;
        private final String description;
    }
}
