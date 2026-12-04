package com.commercefoundry.domainlayer.storetheme.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeErrorCode;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.storetheme")
public class StoreThemeExceptionHandler {
    @ExceptionHandler(StoreThemeException.class)
    public ResponseEntity<Response<Void>> domainError(StoreThemeException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(code.getCode(), exception.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> unreadable(HttpMessageNotReadableException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, StoreThemeErrorCode.INVALID_REQUEST.getCode()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> badParameter(MethodArgumentTypeMismatchException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, StoreThemeErrorCode.PARAMETER_TYPE_INVALID.getCode()));
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
            .cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
