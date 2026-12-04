package com.commercefoundry.domainlayer.conversation.adapter.in.exception;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode.PARAMETER_REQUIRED;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode.PARAMETER_TYPE_INVALID;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.ConversationMetricsAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller.ConversationMetricsInternalController;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {ConversationMetricsInternalController.class, ConversationMetricsAdminController.class})
public class ConversationMetricsExceptionHandler {

    @ExceptionHandler(ConversationMetricsException.class)
    public ResponseEntity<Response<Void>> metrics(ConversationMetricsException exception) {
        var error = exception.getErrorCode();
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return ValidationErrorSupport.toResponse(exception, PARAMETER_TYPE_INVALID.getCode());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> missingParameter(MissingServletRequestParameterException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), PARAMETER_REQUIRED.getCode());
    }
}
