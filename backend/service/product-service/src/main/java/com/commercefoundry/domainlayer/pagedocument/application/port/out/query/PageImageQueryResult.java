package com.commercefoundry.domainlayer.pagedocument.application.port.out.query;

import java.time.Instant;
import java.util.Map;

public final class PageImageQueryResult {
    private PageImageQueryResult() {
    }

    public record Ticket(String uploadUrl, String method, Map<String, String> headers, Instant expiresAt) {
        public Ticket {
            headers = Map.copyOf(headers);
        }

        @Override
        public String toString() {
            return "Ticket[redacted]";
        }
    }

    /** 검증한 원본을 복사한 비공개 객체. 키는 원장에만 두고 응답 · 로그에 싣지 않는다. */
    public record Stored(String objectKey, long contentLength) {
        @Override
        public String toString() {
            return "Stored[redacted]";
        }
    }
}
