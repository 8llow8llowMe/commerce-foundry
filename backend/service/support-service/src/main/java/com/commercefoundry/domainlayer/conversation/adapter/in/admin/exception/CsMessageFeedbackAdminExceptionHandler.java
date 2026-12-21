package com.commercefoundry.domainlayer.conversation.adapter.in.admin.exception;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_FEEDBACK_PAGE_SIZE;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_FEEDBACK_PERIOD;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode.INVALID_REQUEST;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.FEEDBACK_PAGE_SIZE;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.CsMessageFeedbackAdminController;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import jakarta.validation.constraints.Min;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 운영자 AI 답변 피드백 어드민 API(#472)의 도메인 · 검증 오류를 {@code Response.fail} 봉투로 바꾼다. 성공처럼 오류도 {@code no-store} 다.
 * 날짜 파라미터의 형식 오류 · 누락은 기간 코드 {@code SUPPORT_127}, 개선 목록의 크기 형식 오류는 {@code SUPPORT_128} 이다.
 * 대화의 AI 답변 목록은 어드민 메시지 목록과 같은 코드다 — 형식 오류 {@code SUPPORT_100}, 범위 오류는 Processor 의 {@code SUPPORT_114} · {@code SUPPORT_115}.
 * {@code @PreAuthorize} 거부는 security-core 의 advice 가 받는다.
 */
@RestControllerAdvice(assignableTypes = CsMessageFeedbackAdminController.class)
@ConditionalOnProperty(prefix = "support.ai-feedback", name = "enabled", havingValue = "true")
public class CsMessageFeedbackAdminExceptionHandler {

    @ExceptionHandler(ConversationException.class)
    public ResponseEntity<Response<Void>> conversation(ConversationException exception) {
        var code = exception.getErrorCode();
        return noStore(ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), exception.getMessage())));
    }

    /** 저장소 조회 · 트랜잭션 실패 — 상담 지표와 같은 503 {@code SUPPORT_504}. */
    @ExceptionHandler(ConversationMetricsException.class)
    public ResponseEntity<Response<Void>> unavailable(ConversationMetricsException exception) {
        var code = exception.getErrorCode();
        return noStore(ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), code.getMessage())));
    }

    /** 본문 검증 — 사유 SUPPORT_125 · 메모 SUPPORT_126. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> invalidBody(MethodArgumentNotValidException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode()));
    }

    /** 경로 변수 · 쿼리 파라미터 제약 — 대화 아이디 SUPPORT_116 · 크기 SUPPORT_128. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> invalidParameter(HandlerMethodValidationException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode()));
    }

    /** 깨진 JSON · 빈 본문 · 사유 자리의 객체 같은 타입 오류. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> unreadable(HttpMessageNotReadableException exception) {
        return noStore(ValidationErrorSupport.toResponse(exception, INVALID_REQUEST.getCode()));
    }

    /** 페이지 크기의 형식 오류는 파라미터에 선언된 개선 목록의 크기 제약을 확인한다. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> mismatch(MethodArgumentTypeMismatchException exception) {
        String parameter = exception.getName();
        Min minimum = exception.getParameter().getParameterAnnotation(Min.class);
        String code = "size".equals(parameter) && minimum != null && FEEDBACK_PAGE_SIZE.equals(minimum.message())
            ? INVALID_FEEDBACK_PAGE_SIZE.getCode() : codeOf(parameter);
        return noStore(ValidationErrorSupport.toResponse(exception, code));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> missing(MissingServletRequestParameterException exception) {
        return noStore(ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), codeOf(exception.getParameterName())));
    }

    private static String codeOf(String parameter) {
        return switch (parameter) {
            case "from", "to" -> INVALID_FEEDBACK_PERIOD.getCode();
            default -> INVALID_REQUEST.getCode();
        };
    }

    private static ResponseEntity<Response<Void>> noStore(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
