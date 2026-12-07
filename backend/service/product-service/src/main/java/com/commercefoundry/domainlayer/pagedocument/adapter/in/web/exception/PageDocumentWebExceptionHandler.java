package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.controller.PageDocumentWebController;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(assignableTypes = PageDocumentWebController.class)
public class PageDocumentWebExceptionHandler {
    @ExceptionHandler(PageDocumentWebException.class)
    public ResponseEntity<Response<Void>> handle(PageDocumentWebException exception) {
        var error = exception.getErrorCode();
        return ResponseEntity.status(error.getStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
