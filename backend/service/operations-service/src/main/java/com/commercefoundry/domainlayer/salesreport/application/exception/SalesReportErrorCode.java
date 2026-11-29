package com.commercefoundry.domainlayer.salesreport.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 어드민 매출 리포트 API 오류 코드 ({@code coding-conventions.md} §8, {@code sales-report.md} §7).
 *
 * <p>대역 — {@code 00x} 없는 리소스(404) · 요청 기간(400) · 요청 키 충돌(409), {@code 1xx} 요청 검증(400, 필드별 문구는 {@link SalesReportValidationMessage}),
 * {@code 5xx} 기능 꺼짐 · 처리 불가(503). 작업 실패 코드({@code SALES_REPORT_DISABLED} 처럼 숫자 없는 이름)는 작업 엔진의 오류 코드라 이 표와 별개다.
 */
@Getter
@RequiredArgsConstructor
public enum SalesReportErrorCode {

    NOT_FOUND_REPORT("SALES_REPORT_001", "매출 리포트를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    PERIOD_NOT_FINISHED("SALES_REPORT_002", "아직 끝나지 않은 기간의 리포트는 만들 수 없습니다.", HttpStatus.BAD_REQUEST),
    REQUEST_KEY_CONFLICT("SALES_REPORT_003", "같은 요청 키로 다른 기간의 리포트를 이미 요청했습니다.", HttpStatus.CONFLICT),
    REGISTER_CONFLICT("SALES_REPORT_004", "같은 요청이 동시에 들어왔습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    INVALID_REQUEST("SALES_REPORT_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("SALES_REPORT_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("SALES_REPORT_199", "필수 요청 값이 없습니다.", HttpStatus.BAD_REQUEST),
    DISABLED("SALES_REPORT_501", "매출 리포트 기능이 꺼져 있습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    REGISTER_UNAVAILABLE("SALES_REPORT_502", "리포트 요청을 지금 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
