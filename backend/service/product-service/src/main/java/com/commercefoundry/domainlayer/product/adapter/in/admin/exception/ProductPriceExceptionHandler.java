package com.commercefoundry.domainlayer.product.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 추가 통화 가격 편집 (#20 B2). 요청 바인딩 검증은 기존 ProductExceptionHandler 가 처리한다.
 * 서비스 공용 advice 보다 좁은 쪽이라 먼저 서게 한다(같은 서비스의 Stock · RestockAlert 핸들러와 같다).
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.product.adapter.in.admin")
public class ProductPriceExceptionHandler {
    @ExceptionHandler(ProductPriceException.class)
    public ResponseEntity<Response<Void>> handle(ProductPriceException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), exception.getMessage()));
    }
}
