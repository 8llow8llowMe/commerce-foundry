package com.commercefoundry.domainlayer.conversation.adapter.in.admin.exception;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_REQUEST;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.ConversationAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.ConversationRetentionHoldAdminController;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 상담 대화 어드민 API 의 도메인 · 요청 검증 오류를 {@code Response.fail} 봉투로 바꾼다. {@code @PreAuthorize} 거부는 security-core 의 advice 가 받는다.
 */
@RestControllerAdvice(assignableTypes = {ConversationAdminController.class, ConversationRetentionHoldAdminController.class})
public class ConversationAdminExceptionHandler {

    @ExceptionHandler(ConversationException.class)
    public ResponseEntity<Response<Void>> conversation(ConversationException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), exception.getMessage()));
    }

    /**
     * 본문 · 목록 조건 Bean Validation 실패 — 코드는 {@code ConversationValidationMessage} 접두어(116~)를 따른다.
     * 목록 조건의 형식 오류(목록에 없는 상태 값 등)는 변환 예외 원문을 싣지 않고 SUPPORT_100 고정 문구로 낸다.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> invalidBody(MethodArgumentNotValidException exception) {
        if (exception.getBindingResult().getFieldErrors().stream().anyMatch(FieldError::isBindingFailure)) {
            return ResponseEntity.badRequest().body(Response.fail(INVALID_REQUEST.getCode(), "요청 조건 형식이 올바르지 않습니다."));
        }
        return ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode());
    }

    /** 경로 변수 · 쿼리 파라미터 제약 실패. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> invalidParameter(HandlerMethodValidationException exception) {
        return ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode());
    }

    /** 깨진 JSON · 목록에 없는 상태 값. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> unreadable(HttpMessageNotReadableException exception) {
        return ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode());
    }

    /** 숫자 자리에 문자 · 목록에 없는 상태 쿼리 값. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> mismatch(MethodArgumentTypeMismatchException exception) {
        return ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode());
    }
}
