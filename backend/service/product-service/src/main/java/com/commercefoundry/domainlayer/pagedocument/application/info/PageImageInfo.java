package com.commercefoundry.domainlayer.pagedocument.application.info;

import java.time.Instant;
import java.util.Map;

/** 페이지 이미지 업로드 발급과 관리자 미리보기 Info. 서명 URL · 헤더 · 키 · 바이트를 toString 에 싣지 않는다. */
public final class PageImageInfo {
    private PageImageInfo() {
    }

    public record Ticket(String uploadKey, String uploadUrl, String method, Map<String, String> headers, Instant expiresAt) {
        public Ticket {
            headers = Map.copyOf(headers);
        }

        @Override
        public String toString() {
            return "Ticket[redacted]";
        }
    }

    /** @param contentType 원장에 확정한 MIME — 스토리지 HEAD 의 값을 쓰지 않는다 */
    public record Preview(String contentType, byte[] bytes) {
        @Override
        public String toString() {
            return "Preview[contentType=" + contentType + ", length=" + bytes.length + "]";
        }
    }
}
