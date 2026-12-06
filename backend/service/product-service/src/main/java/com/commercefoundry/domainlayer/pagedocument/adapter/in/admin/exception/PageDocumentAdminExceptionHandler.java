package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller.PageDocumentAdminController;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = PageDocumentAdminController.class)
public class PageDocumentAdminExceptionHandler {
    @ExceptionHandler(PageDocumentAdminException.class)
    public ResponseEntity<Response<Void>> handle(PageDocumentAdminException exception) {
        var error = exception.getErrorCode();
        return ResponseEntity.status(error.getStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
