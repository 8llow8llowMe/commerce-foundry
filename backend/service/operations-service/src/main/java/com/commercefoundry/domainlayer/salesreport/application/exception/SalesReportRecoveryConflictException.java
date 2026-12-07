package com.commercefoundry.domainlayer.salesreport.application.exception;

/** 날짜가 확정된 정기 작업의 결과를 다른 시도가 먼저 저장했다. */
public class SalesReportRecoveryConflictException extends RuntimeException {

    public SalesReportRecoveryConflictException(Throwable cause) {
        super("정기 매출 리포트 결과가 이미 저장됐습니다.", cause);
    }
}
