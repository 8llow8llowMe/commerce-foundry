package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.exception;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.controller.PageImageWebController;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 익명 게시 이미지의 오류 봉투 (#75). {@code <img>} 요청은 {@code Accept: image/*} 가 보통이라, Content-Type 을 정하지 않은 봉투는
 * 내용 협상에 실패해 빈 본문으로 나간다. 그래서 Content-Type 을 JSON 으로 정한다. 관리자 미리보기 핸들러와 같은 모양이며 진입 간 타입을 공유하지 않아 따로 둔다.
 *
 * <p>모든 오류는 {@code no-store} 다 — 404 는 기본적으로 캐시할 수 있는 상태라, 명시하지 않으면 게시 직후에도 깨진 이미지가 공유 캐시에 남는다.
 * 동시 읽기 포화만 {@code Retry-After} 를 붙인다. 스토리지 장애의 503 은 같은 코드라도 다시 시도 시점을 약속하지 않는다.
 * 경로 변수가 모두 문자열이라 형식 오류는 Facade 가 도메인 오류로 낸다 — 검증 · 타입 불일치 핸들러가 필요 없다.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 1)
@RestControllerAdvice(assignableTypes = PageImageWebController.class)
public class PageImageWebExceptionHandler {
    static final String BUSY_RETRY_AFTER_SECONDS = "1";

    @ExceptionHandler(PageDocumentWebException.class)
    public ResponseEntity<Response<Void>> handle(PageDocumentWebException exception) {
        var error = exception.getErrorCode();
        var response = ResponseEntity.status(error.getStatus()).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore());
        if (exception.isBusy()) {
            response.header(HttpHeaders.RETRY_AFTER, BUSY_RETRY_AFTER_SECONDS);
        }
        return response.body(Response.fail(error.getCode(), error.getMessage()));
    }
}
