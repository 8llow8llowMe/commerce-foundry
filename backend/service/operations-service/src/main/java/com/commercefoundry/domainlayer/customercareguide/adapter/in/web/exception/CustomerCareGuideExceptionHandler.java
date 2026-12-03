package com.commercefoundry.domainlayer.customercareguide.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideErrorCode;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideException;
import jakarta.validation.ConstraintViolation;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.customercareguide")
public class CustomerCareGuideExceptionHandler {

    @ExceptionHandler(CustomerCareGuideException.class)
    public ResponseEntity<Response<Void>> handleDomain(CustomerCareGuideException exception) {
        var error = exception.getErrorCode();
        return ResponseEntity.status(error.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handleArgument(MethodArgumentNotValidException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, CustomerCareGuideErrorCode.INVALID_REQUEST.getCode()));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleMethod(HandlerMethodValidationException exception) {
        if (exception.getBeanResults().isEmpty()) {
            return noStore(ValidationErrorSupport.toResponse(exception, CustomerCareGuideErrorCode.INVALID_REQUEST.getCode()));
        }

        // 경로와 함께 검증된 요청 본문도 DTO 필드 이름과 선언 순서로 돌려준다.
        var body = exception.getBeanResults().getFirst();
        var binding = new BeanPropertyBindingResult(body.getArgument(), body.getObjectName());
        exception.getBeanResults().forEach(result -> result.getAllErrors().forEach(binding::addError));
        exception.getValueResults().forEach(result -> result.getResolvableErrors().forEach(error -> {
            String field = result.getMethodParameter().getParameterName();
            var fieldError = new FieldError(body.getObjectName(), field == null ? "request" : field, null, false,
                error.getCodes(), error.getArguments(), error.getDefaultMessage());
            wrapViolation(result, error, fieldError);
            binding.addError(fieldError);
        }));
        return handleArgument(new MethodArgumentNotValidException(body.getMethodParameter(), binding));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleNotReadable(HttpMessageNotReadableException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, CustomerCareGuideErrorCode.INVALID_REQUEST.getCode()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, CustomerCareGuideErrorCode.PARAMETER_TYPE_INVALID.getCode()));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissing(MissingServletRequestParameterException exception) {
        return noStore(ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), CustomerCareGuideErrorCode.PARAMETER_REQUIRED.getCode()));
    }

    private static void wrapViolation(ParameterValidationResult result, MessageSourceResolvable error, FieldError fieldError) {
        if (error instanceof ObjectError objectError) {
            if (objectError.contains(ConstraintViolation.class)) {
                fieldError.wrap(objectError.unwrap(ConstraintViolation.class));
            }
            return;
        }
        try {
            fieldError.wrap(result.unwrap(error, ConstraintViolation.class));
        } catch (IllegalArgumentException noViolation) {
            // 호출부가 만든 오류면 메시지와 제약 이름만 사용한다.
        }
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
            .cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
