package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageErrorCode;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageException;
import jakarta.validation.ConstraintViolation;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * AI 사용량 원장 internal(#222 A1)의 도메인 · 요청 검증 오류를 {@code Response.fail} 봉투로 바꾼다. 응답은 모두 {@code no-store} 다.
 *
 * <p>한도 초과({@code AiBudgetExceededException})도 상위 {@link AiUsageException} 로 받아 429 · {@code AI_USAGE_001} 이고 {@code Retry-After} 를 붙이지 않는다 —
 * 풀리는 때가 다음 달이라 재시도 신호가 아니다. 본문에 누계 · 한도 · 예상치를 싣지 않는다. {@code Exception} 을 통째로 잡지 않는다 — {@code @PreAuthorize} 거부는
 * security-core advice 가, 남는 오류는 공통 폴백({@code COMMON_000})이 받는다.
 */
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.aiusage")
public class AiUsageExceptionHandler {

    private static final String INVALID_REQUEST = AiUsageErrorCode.INVALID_REQUEST.getCode();

    @ExceptionHandler(AiUsageException.class)
    public ResponseEntity<Response<Void>> handleAiUsageException(AiUsageException exception) {
        AiUsageErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(errorCode.getHttpStatus()).cacheControl(CacheControl.noStore()).body(Response.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST));
    }

    /**
     * 경로 변수 검증 실패. 정산은 제약 붙은 경로 변수({@code callId})와 {@code @RequestBody @Valid} 가 한 메서드에 있어 Spring 이 본문 검증까지 묶어 이 예외로 던진다 —
     * 본문 결과가 있으면 본문 검증 예외 모양(필드명 · record 선언 순서)으로 옮긴다 ({@code coding-conventions.md} §8-2).
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleHandlerMethodValidation(HandlerMethodValidationException exception) {
        if (exception.getBeanResults().isEmpty()) {
            return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST));
        }
        return noStore(ValidationErrorSupport.toResponse(asBodyValidationException(exception), INVALID_REQUEST));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleNotReadable(HttpMessageNotReadableException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, AiUsageErrorCode.PARAMETER_TYPE_INVALID.getCode()));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissingParameter(MissingServletRequestParameterException exception) {
        return noStore(ValidationErrorSupport.toMissingParameterResponse(
            exception.getParameterName(), AiUsageErrorCode.PARAMETER_REQUIRED.getCode()));
    }

    private static MethodArgumentNotValidException asBodyValidationException(HandlerMethodValidationException exception) {
        ParameterErrors body = exception.getBeanResults().getFirst();
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(body.getArgument(), body.getObjectName());
        exception.getBeanResults().forEach(result -> result.getAllErrors().forEach(bindingResult::addError));
        exception.getValueResults().forEach(result -> {
            String field = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(error -> {
                FieldError fieldError = new FieldError(
                    body.getObjectName(), field == null ? "request" : field, result.getArgument(), false,
                    error.getCodes(), error.getArguments(), error.getDefaultMessage()
                );
                wrapOriginalViolation(result, error, fieldError);
                bindingResult.addError(fieldError);
            });
        });
        return new MethodArgumentNotValidException(body.getMethodParameter(), bindingResult);
    }

    private static void wrapOriginalViolation(ParameterValidationResult result, MessageSourceResolvable error, FieldError fieldError) {
        if (error instanceof ObjectError objectError) {
            if (objectError.contains(ConstraintViolation.class)) {
                fieldError.wrap(objectError.unwrap(ConstraintViolation.class));
            }
            return;
        }
        try {
            fieldError.wrap(result.unwrap(error, ConstraintViolation.class));
        } catch (IllegalArgumentException noViolation) {
            // 호출부가 직접 만든 오류다. 제약 이름으로만 자리를 판정한다.
        }
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
