package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller.AssistantSalesQuestionAdminController;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AssistantSalesQuestionAdminController.class)
public class AssistantSalesQuestionExceptionHandler {

    @ExceptionHandler(AssistantSalesQuestionException.class)
    public ResponseEntity<Response<Void>> handleQuestion(AssistantSalesQuestionException exception) {
        return failure(exception.getErrorCode());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Response<Void>> handleStorageFailure() {
        return failure(AssistantSalesQuestionErrorCode.READ_UNAVAILABLE);
    }

    private static ResponseEntity<Response<Void>> failure(AssistantSalesQuestionErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }
}
