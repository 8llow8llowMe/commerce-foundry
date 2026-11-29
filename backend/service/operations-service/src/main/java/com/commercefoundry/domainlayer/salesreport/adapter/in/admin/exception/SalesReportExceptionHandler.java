package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * salesreport 컨텍스트 어드민 API 의 도메인 · 요청 검증 오류를 {@code Response.fail} 봉투로 바꾼다. 범위를 salesreport 패키지로 좁힌다.
 * 작업을 등록하다 받은 작업 엔진 예외({@code JobException})도 여기서 자기 코드로 번역한다 ({@code architecture-guide.md} §3 허용 목록 3).
 * {@code @PreAuthorize} 거부는 security-core 의 {@code SecurityExceptionAdvice}(가장 높은 우선순위)가 받는다. 이 API 는 본문이 없다.
 */
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.salesreport")
public class SalesReportExceptionHandler {

    @ExceptionHandler(SalesReportException.class)
    public ResponseEntity<Response<Void>> handleSalesReportException(SalesReportException exception) {
        SalesReportErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(errorCode.getHttpStatus()).body(Response.fail(errorCode.getCode(), exception.getMessage()));
    }

    /** 같은 키 동시 등록에서 졌는데 이긴 작업도 이미 끝났다 → 다시 시도. 그 밖의 등록 실패는 처리 불가로 답한다(작업 엔진 코드 · 원문을 내보내지 않는다). */
    @ExceptionHandler(JobException.class)
    public ResponseEntity<Response<Void>> handleJobException(JobException exception) {
        SalesReportErrorCode errorCode = exception.getErrorCode() == JobErrorCode.JOB_DEDUP_CONFLICT
            ? SalesReportErrorCode.REGISTER_CONFLICT : SalesReportErrorCode.REGISTER_UNAVAILABLE;
        return ResponseEntity.status(errorCode.getHttpStatus()).body(Response.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    /** {@code @RequestParam} · {@code @RequestHeader} · {@code @PathVariable} 의 Bean Validation 실패. 코드는 {@code SalesReportValidationMessage} 접두어를 따른다. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleHandlerMethodValidation(HandlerMethodValidationException exception) {
        return ValidationErrorSupport.toResponse(exception, SalesReportErrorCode.INVALID_REQUEST.getCode());
    }

    /** 없는 기간 단위({@code period=YEARLY}) · 날짜 형식 오류({@code date=2026/11/18}) · 숫자가 아닌 아이디. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return ValidationErrorSupport.toResponse(exception, SalesReportErrorCode.PARAMETER_TYPE_INVALID.getCode());
    }

    /** {@code period} 가 빠졌다. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissingParameter(MissingServletRequestParameterException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), SalesReportErrorCode.PARAMETER_REQUIRED.getCode());
    }

    /** {@code Idempotency-Key} 헤더가 빠졌다. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Response<Void>> handleMissingHeader(MissingRequestHeaderException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getHeaderName(), SalesReportErrorCode.PARAMETER_REQUIRED.getCode());
    }
}
