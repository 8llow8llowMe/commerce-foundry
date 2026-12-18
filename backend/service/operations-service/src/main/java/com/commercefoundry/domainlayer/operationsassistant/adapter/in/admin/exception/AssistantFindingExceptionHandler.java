package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller.AssistantFindingAdminController;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 운영 비서 탐지 결과 어드민 오류 (#224 P3-1). 범위를 이 컨트롤러로 좁힌다 — 질문 API 는 {@code AssistantSalesQuestionExceptionHandler} 가 받는다.
 * 모든 응답은 {@code no-store} 이고 예외 원문 · 종류 · 원천 아이디를 싣지 않는다. 권한 거부는 보안 advice 가 답한다 — {@code Exception} 을 통째로 잡지 않는다.
 */
@RestControllerAdvice(assignableTypes = AssistantFindingAdminController.class)
public class AssistantFindingExceptionHandler {

    @ExceptionHandler(AssistantFindingException.class)
    public ResponseEntity<Response<Void>> handleFinding(AssistantFindingException exception) {
        return failure(exception.getErrorCode());
    }

    /** 저장소 · 트랜잭션 실패는 503 {@code ASSISTANT_FINDING_501} 이다. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Response<Void>> handleStorageFailure() {
        return failure(AssistantFindingErrorCode.READ_UNAVAILABLE);
    }

    /** page · size · type 제약 위반. 코드는 {@code AssistantFindingValidationMessage} 접두어를 따르고, 코드 없는 메시지는 {@code ASSISTANT_FINDING_100} 이다. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleHandlerMethodValidation(HandlerMethodValidationException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, AssistantFindingErrorCode.INVALID_REQUEST.getCode()));
    }

    /** 없는 상태 값({@code status=DONE})은 {@code ASSISTANT_FINDING_100}, 숫자가 아닌 page · size 는 {@code ASSISTANT_FINDING_198} 이다. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        var code = "status".equals(exception.getName()) ? AssistantFindingErrorCode.INVALID_REQUEST : AssistantFindingErrorCode.PARAMETER_TYPE_INVALID;
        return noStore(ValidationErrorSupport.toResponse(exception, code.getCode()));
    }

    private static ResponseEntity<Response<Void>> failure(AssistantFindingErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore()).body(Response.fail(error.getCode(), error.getMessage()));
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
