package com.commercefoundry.domainlayer.product.adapter.in.internal.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 관리 이미지 교체의 업무 오류만 처리한다 (#678). 요청 검증 · {@code PRODUCT_001} · {@code PRODUCT_010} 은 서비스 공용 ProductExceptionHandler 가 처리한다. */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(basePackages = "com.commercefoundry.domainlayer.product.adapter.in.internal")
public class ProductDetailImageExceptionHandler {

    @ExceptionHandler(ProductDetailImageException.class)
    public ResponseEntity<Response<Void>> handle(ProductDetailImageException exception) {
        var code = exception.getErrorCode();
        return ResponseEntity.status(code.getHttpStatus()).body(Response.fail(code.getCode(), exception.getMessage()));
    }
}
