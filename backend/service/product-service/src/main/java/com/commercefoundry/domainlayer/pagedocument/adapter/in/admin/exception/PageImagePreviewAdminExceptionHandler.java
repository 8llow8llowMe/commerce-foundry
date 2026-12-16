package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.common.exception.ValidationErrorSupport;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.controller.PageImagePreviewAdminController;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 페이지 이미지 미리보기의 오류 봉투. 미리보기는 이미지를 받겠다는 요청({@code Accept: image/*})이 보통이라, Content-Type 을 정하지 않은 봉투는
 * 내용 협상에 실패해 빈 본문으로 나간다. 그래서 도메인 오류뿐 아니라 경로 변수 검증 · 형식 오류도 이 advice 가 받아 Content-Type 을 JSON 으로 정한다
 * — 서비스 공통 {@code ProductExceptionHandler} 보다 먼저 고르도록 {@code @Order} 를 단다. 코드는 그 핸들러와 같다.
 *
 * <p>동시 읽기 포화만 {@code Retry-After} 를 붙인다. 스토리지 장애의 503 은 같은 코드라도 다시 시도 시점을 약속하지 않는다.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(assignableTypes = PageImagePreviewAdminController.class)
public class PageImagePreviewAdminExceptionHandler {
    static final String BUSY_RETRY_AFTER_SECONDS = "1";

    @ExceptionHandler(PageDocumentAdminException.class)
    public ResponseEntity<Response<Void>> handle(PageDocumentAdminException exception) {
        var error = exception.getErrorCode();
        var response = ResponseEntity.status(error.getStatus());
        if (exception.isBusy()) {
            response.header(HttpHeaders.RETRY_AFTER, BUSY_RETRY_AFTER_SECONDS);
        }
        return json(response.body(Response.fail(error.getCode(), error.getMessage())));
    }

    /** 경로 변수 검증(페이지 아이디 양수). 미리보기에는 본문이 없어 값 파라미터 결과만 있다. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Response<Void>> handleValidation(HandlerMethodValidationException exception) {
        return json(ValidationErrorSupport.toResponse(exception, ProductErrorCode.INVALID_REQUEST.getCode()));
    }

    /** 페이지 아이디 자리에 숫자가 아닌 값. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Response<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return json(ValidationErrorSupport.toResponse(exception, ProductErrorCode.PARAMETER_TYPE_INVALID.getCode()));
    }

    private static ResponseEntity<Response<Void>> json(ResponseEntity<Response<Void>> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
            .contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
