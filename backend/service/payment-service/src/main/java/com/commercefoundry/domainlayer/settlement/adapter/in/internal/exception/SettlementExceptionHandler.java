package com.commercefoundry.domainlayer.settlement.adapter.in.internal.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.dto.ValidationErrorItem;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementValidationMessage;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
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
 * 정산 컨트롤러(internal 대사 · 어드민 조회 #219 PR3a · 어드민 직접 해소 PR3b)의 업무 · 요청 검증 오류를 {@code Response.fail} 봉투로 바꾼다. 범위는 settlement 패키지 전체라 어드민 진입도 덮는다 —
 * payment 의 요청 검증 advice({@code PaymentExceptionHandler}, 범위 {@code domainlayer.payment})와 같은 컨트롤러를 두고 겹치지 않는다. 폴백 코드(깨진 JSON · 형식 오류)는
 * 서비스 공용 {@code PAYMENT_100} 이다 ({@code coding-conventions.md} §8-2).
 *
 * <p>{@code Exception} · {@code RuntimeException} 을 통째로 잡지 않는다 — {@code @PreAuthorize} 거부는 security-core advice 가 받는다.
 * 대사 트랜잭션 시간 초과(Spring {@code QueryTimeoutException} · {@code TransactionTimedOutException})는 Facade 가 {@code SETTLEMENT_004}(503, 재시도 가능)로 번역해
 * 올리므로 여기서 따로 받지 않는다. 5xx 로그는 코드와 원인 타입만 남긴다(원인 메시지 · 결제키를 남기지 않는다). 직접 해소 본문(해소 사유)은 자유 입력이라 어떤 로그에도 싣지 않는다 —
 * 이 핸들러는 요청 본문 · 거부된 값을 로그에 남기지 않는다.
 */
@Slf4j
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.settlement")
public class SettlementExceptionHandler {

    private static final String CODE_DELIMITER = ":";

    @ExceptionHandler(SettlementException.class)
    public ResponseEntity<Response<Void>> handleSettlement(SettlementException exception) {
        SettlementErrorCode errorCode = exception.getErrorCode();
        if (errorCode.getHttpStatus().is5xxServerError()) {
            log.warn("settlement request failed. code={}, causeType={}", errorCode.getCode(),
                exception.getCause() == null ? null : exception.getCause().getClass().getSimpleName());
        }
        return ResponseEntity.status(errorCode.getHttpStatus()).cacheControl(CacheControl.noStore())
            .body(Response.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    /** {@code @RequestBody @Valid} 실패 — 코드는 {@code SettlementValidationMessage} 접두어를 따른다. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Response<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
        return ValidationErrorSupport.toResponse(exception, PaymentErrorCode.INVALID_REQUEST.getCode());
    }

    /** 깨진 JSON · 날짜 형식 오류(yyyy-MM-dd 아님 · 없는 날짜). */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Response<Void>> handleNotReadable(HttpMessageNotReadableException exception) {
        return ValidationErrorSupport.toResponse(exception, PaymentErrorCode.INVALID_REQUEST.getCode());
    }

    /** 어드민 정산 조회의 {@code page} · {@code size} 범위 검증 실패 — 코드는 {@code SettlementValidationMessage} 접두어를 따른다 (#219 PR3a). */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleHandlerMethodValidation(HandlerMethodValidationException exception) {
        return ValidationErrorSupport.toResponse(exception, PaymentErrorCode.INVALID_REQUEST.getCode());
    }

    /**
     * 어드민 정산 조회의 바인딩 단계 형식 오류 — 날짜(from · to)가 yyyy-MM-dd 가 아니거나 없는 날짜면 {@code SETTLEMENT_104} · {@code 106},
     * 처리 상태 · 종류가 목록에 없는 값이면 {@code 109} · {@code 110}. 그 밖의 파라미터는 서비스 공용 {@code PAYMENT_198} 이다.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return switch (exception.getName()) {
            case "from" -> fieldError(SettlementValidationMessage.QUERY_FROM_FORMAT, "from");
            case "to" -> fieldError(SettlementValidationMessage.QUERY_TO_FORMAT, "to");
            case "status" -> fieldError(SettlementValidationMessage.MISMATCH_STATUS_INVALID, "status");
            case "type" -> fieldError(SettlementValidationMessage.MISMATCH_TYPE_INVALID, "type");
            default -> ValidationErrorSupport.toResponse(exception, PaymentErrorCode.PARAMETER_TYPE_INVALID.getCode());
        };
    }

    /** 어드민 정산 요약의 필수 날짜(from · to) 누락 — {@code SETTLEMENT_103} · {@code 105}. 그 밖의 파라미터는 서비스 공용 {@code PAYMENT_199} 이다. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissingParameter(MissingServletRequestParameterException exception) {
        return switch (exception.getParameterName()) {
            case "from" -> fieldError(SettlementValidationMessage.QUERY_FROM_REQUIRED, "from");
            case "to" -> fieldError(SettlementValidationMessage.QUERY_TO_REQUIRED, "to");
            default -> ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), PaymentErrorCode.PARAMETER_REQUIRED.getCode());
        };
    }

    /** {@code "SETTLEMENT_1xx:메시지"} 상수를 필드 오류 하나짜리 봉투로 만든다. */
    private static ResponseEntity<Response<Void>> fieldError(String validationMessage, String field) {
        int delimiter = validationMessage.indexOf(CODE_DELIMITER);
        String code = validationMessage.substring(0, delimiter);
        String message = validationMessage.substring(delimiter + 1);
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
            .body(Response.fail(code, message, List.of(new ValidationErrorItem(code, field, message))));
    }
}
