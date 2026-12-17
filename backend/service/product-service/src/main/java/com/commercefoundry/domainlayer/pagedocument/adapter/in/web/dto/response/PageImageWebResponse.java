package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 익명 게시 이미지 본문 (#75). JSON 으로 내보내지 않고 컨트롤러가 원장의 MIME 과 바이트로 응답한다. 동시 읽기 자리를 쥐고 있어
 * 컨트롤러가 바이트를 다 쓴 뒤 닫는다. 객체 키 · 소유 페이지 아이디는 싣지 않는다.
 */
@Schema(hidden = true)
public record PageImageWebResponse(String contentType, byte[] bytes, Runnable release) implements AutoCloseable {
    @Override
    public void close() {
        release.run();
    }

    @Override
    public String toString() {
        return "PageImageWebResponse[contentType=" + contentType + ", length=" + bytes.length + "]";
    }
}
