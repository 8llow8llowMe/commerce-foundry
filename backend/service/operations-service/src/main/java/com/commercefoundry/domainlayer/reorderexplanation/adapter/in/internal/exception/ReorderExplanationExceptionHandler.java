package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.controller.ReorderExplanationInternalController;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(basePackageClasses = ReorderExplanationInternalController.class)
public class ReorderExplanationExceptionHandler {

    @ExceptionHandler(ReorderExplanationException.class)
    public ResponseEntity<Response<Void>> handle(ReorderExplanationException exception) {
        return error(exception.getErrorCode());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> malformed(HttpMessageNotReadableException exception) {
        return error(ReorderExplanationErrorCode.INVALID_REQUEST);
    }

    private static ResponseEntity<Response<Void>> error(ReorderExplanationErrorCode code) {
        return ResponseEntity.status(code.getHttpStatus()).cacheControl(CacheControl.noStore()).body(Response.fail(code.getCode(), code.getMessage()));
    }
}
