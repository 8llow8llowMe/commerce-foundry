package com.commercefoundry.domainlayer.paymentobservation.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 결제 관측 internal API 의 오류 봉투. payment 의 요청 검증 advice(범위 {@code domainlayer.payment.})는 이 패키지에 닿지 않으므로
 * 바인딩 단계 오류도 여기서 서비스 공용 코드로 답한다 — 형식 오류 {@code PAYMENT_198}, 필수 파라미터 누락 {@code PAYMENT_199} (#224).
 * 거부된 값 · 원인 메시지는 응답 · 로그에 싣지 않는다.
 */
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.paymentobservation")
public class PaymentObservationExceptionHandler {

    @ExceptionHandler(PaymentObservationException.class)
    public ResponseEntity<Response<Void>> handlePaymentObservation(PaymentObservationException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), code.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return ValidationErrorSupport.toResponse(exception, PaymentErrorCode.PARAMETER_TYPE_INVALID.getCode());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Response<Void>> handleMissingParameter(MissingServletRequestParameterException exception) {
        return ValidationErrorSupport.toMissingParameterResponse(exception.getParameterName(), PaymentErrorCode.PARAMETER_REQUIRED.getCode());
    }
}
