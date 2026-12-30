package com.commercefoundry.domainlayer.migration.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.migration")
public class MigrationExceptionHandler {

    @ExceptionHandler(MigrationException.class)
    public ResponseEntity<Response<Void>> handle(MigrationException exception) {
        MigrationErrorCode code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(code.getCode(), code.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handleBody(MethodArgumentNotValidException exception) {
        return ValidationErrorSupport.toResponse(exception, MigrationErrorCode.INVALID_REQUEST.getCode());
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleMethod(HandlerMethodValidationException exception) {
        return ValidationErrorSupport.toResponse(exception, MigrationErrorCode.INVALID_REQUEST.getCode());
    }

    /** 읽을 수 없는 본문, 빠진 헤더, 숫자가 아닌 경로의 아이디. */
    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Response<Void>> invalidRequest() {
        return handle(new MigrationException(MigrationErrorCode.INVALID_REQUEST));
    }
}
