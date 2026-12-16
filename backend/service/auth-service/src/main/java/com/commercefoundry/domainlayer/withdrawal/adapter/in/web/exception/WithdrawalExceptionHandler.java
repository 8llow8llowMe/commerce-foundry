package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 회원 탈퇴 도메인 오류({@link WithdrawalException})만 {@code Response.fail} 봉투로 바꾼다.
 *
 * <p>member 컨텍스트의 {@code AUTH_003}(회원 없음 · 활성 고객 아님)과 요청 검증 오류는 여기서 잡지 않는다 — 서비스 공용 {@code MemberExceptionHandler}
 * (범위 {@code domainlayer})가 봉투로 만든다. 같은 예외를 두 advice 가 다투지 않게 이쪽은 자기 예외만 잡고 {@code @Order} 로 앞에 선다
 * ({@code ShippingAddressExceptionHandler} 와 같은 방식).
 *
 * <p>원인 예외를 로그하지 않는다 — 원인인 Feign 예외 메시지에 order-service 응답 본문이 들어 있다. 실패 분류 로그는 어댑터가 이미 남겼다.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer")
public class WithdrawalExceptionHandler {

    @ExceptionHandler(WithdrawalException.class)
    public ResponseEntity<Response<Void>> handleWithdrawalException(WithdrawalException exception) {
        WithdrawalErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(errorCode.getHttpStatus()).body(Response.fail(errorCode.getCode(), exception.getMessage()));
    }
}
