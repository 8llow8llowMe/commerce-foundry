package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** 미리보기 오류 봉투 (#75). 포화만 Retry-After 를 붙이고, 모든 오류는 Accept 와 무관하게 JSON 이다. 경로 변수 오류는 PageImageAdminFlowTest 가 본다. */
class PageImagePreviewAdminExceptionHandlerTest {
    private final PageImagePreviewAdminExceptionHandler handler = new PageImagePreviewAdminExceptionHandler();

    @Test
    void onlyASaturatedPreviewAsksTheClientToRetryAfterASecond() {
        var busy = handler.handle(new PageDocumentAdminException(new PageDocumentException(Reason.PREVIEW_BUSY)));
        assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(busy.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(busy.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(busy.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(busy.getBody().dataHeader().resultCode()).isEqualTo("PAGE_DOCUMENT_030");

        for (Reason reason : new Reason[] {Reason.IMAGE_STORAGE, Reason.ASSET_DUPLICATE}) {
            var failure = handler.handle(new PageDocumentAdminException(new PageDocumentException(reason)));
            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(failure.getHeaders().containsHeader(HttpHeaders.RETRY_AFTER)).isFalse();
            assertThat(failure.getBody().dataHeader().resultCode()).isEqualTo("PAGE_DOCUMENT_030");
        }

        var missing = handler.handle(new PageDocumentAdminException(new PageDocumentException(Reason.ASSET_NOT_FOUND)));
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(missing.getHeaders().containsHeader(HttpHeaders.RETRY_AFTER)).isFalse();
        assertThat(missing.getBody().dataHeader().resultCode()).isEqualTo("PAGE_DOCUMENT_003");
    }
}
