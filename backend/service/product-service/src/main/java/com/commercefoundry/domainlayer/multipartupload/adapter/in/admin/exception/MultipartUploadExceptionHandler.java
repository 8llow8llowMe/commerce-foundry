package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import org.springframework.core.annotation.Order;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(0)
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.multipartupload.adapter.in.admin")
public class MultipartUploadExceptionHandler {

    @ExceptionHandler(MultipartUploadException.class)
    public ResponseEntity<Response<Void>> handleDomain(MultipartUploadException exception) {
        return failure(exception.getErrorCode());
    }

    @ExceptionHandler({QueryTimeoutException.class, TransactionTimedOutException.class, PessimisticLockingFailureException.class})
    public ResponseEntity<Response<Void>> handleBusy() {
        return failure(MultipartUploadErrorCode.PROCESSING);
    }

    private ResponseEntity<Response<Void>> failure(MultipartUploadErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
