package com.commercefoundry.domainlayer.conversation.adapter.in.internal.exception;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_HANDOFF_OBSERVATION_MIN_WAIT;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_HANDOFF_OBSERVATION_SIZE;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_REQUEST;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller.ConversationHandoffObservationInternalController;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 장기 미수락 관측 internal API(#471)의 파라미터 오류를 필드별 코드로 바꾼다 — {@code minWaitMinutes} {@code SUPPORT_130} · {@code size} {@code SUPPORT_131} ·
 * 커서 쌍({@code cursor}) {@code SUPPORT_132}. 범위 · 누락 · 형식 오류가 같은 필드 코드다. 성공처럼 오류도 {@code no-store} 다.
 * 모두 인자 바인딩 · 메서드 검증 단계라 {@code @PreAuthorize} 보다 먼저 나고, {@code @PreAuthorize} 거부는 security-core 의 advice 가 받는다.
 * 조회 장애는 여기서 받지 않는다 — 전역 처리기의 5xx 이고 성공 봉투로 바꾸지 않는다.
 */
@RestControllerAdvice(assignableTypes = ConversationHandoffObservationInternalController.class)
public class ConversationHandoffObservationInternalExceptionHandler {

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> invalidParameter(HandlerMethodValidationException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> mismatch(MethodArgumentTypeMismatchException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, codeOf(exception.getName())));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> missing(MissingServletRequestParameterException exception) {
        return noStore(ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), codeOf(exception.getParameterName())));
    }

    private static String codeOf(String parameter) {
        return switch (parameter) {
            case "minWaitMinutes" -> INVALID_HANDOFF_OBSERVATION_MIN_WAIT.getCode();
            case "size" -> INVALID_HANDOFF_OBSERVATION_SIZE.getCode();
            default -> INVALID_REQUEST.getCode();
        };
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
