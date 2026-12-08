package com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.exception;

import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.INVALID_REQUEST;
import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.PARAMETER_REQUIRED;
import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.PARAMETER_TYPE_INVALID;
import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.READ_UNAVAILABLE;
import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.REGISTER_CONFLICT;
import static com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode.REGISTER_UNAVAILABLE;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin")
public class ContributionMarginReportExceptionHandler {

    @ExceptionHandler(ContributionMarginReportException.class)
    public ResponseEntity<Response<Void>> handleReport(ContributionMarginReportException exception) {
        return failure(exception.getErrorCode());
    }

    @ExceptionHandler(JobException.class)
    public ResponseEntity<Response<Void>> handleJob(JobException exception) {
        return failure(exception.getErrorCode() == JobErrorCode.JOB_DEDUP_CONFLICT ? REGISTER_CONFLICT : REGISTER_UNAVAILABLE);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Response<Void>> handleStorageFailure(HttpServletRequest request) {
        return failure(HttpMethod.POST.matches(request.getMethod()) ? REGISTER_UNAVAILABLE : READ_UNAVAILABLE);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleValidation(HandlerMethodValidationException exception) {
        return ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return ValidationErrorSupport.toResponse(exception, PARAMETER_TYPE_INVALID.getCode());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissingParameter(MissingServletRequestParameterException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), PARAMETER_REQUIRED.getCode());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Response<Void>> handleMissingHeader(MissingRequestHeaderException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getHeaderName(), PARAMETER_REQUIRED.getCode());
    }

    private static ResponseEntity<Response<Void>> failure(ContributionMarginReportErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).body(Response.fail(error.getCode(), error.getMessage()));
    }
}
