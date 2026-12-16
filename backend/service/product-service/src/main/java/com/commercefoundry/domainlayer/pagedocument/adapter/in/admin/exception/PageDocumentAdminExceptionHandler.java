package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller.PageDocumentAdminController;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller.PageImageAdminController;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {PageDocumentAdminController.class, PageImageAdminController.class})
public class PageDocumentAdminExceptionHandler {
    /** 이미지 미리보기의 실패도 JSON 봉투다. Content-Type 을 정해 두면 요청의 Accept 와 무관하게 봉투로 쓴다. */
    @ExceptionHandler(PageDocumentAdminException.class)
    public ResponseEntity<Response<Void>> handle(PageDocumentAdminException exception) {
        var error = exception.getErrorCode();
        return ResponseEntity.status(error.getStatus()).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
