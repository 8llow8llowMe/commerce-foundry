package com.commercefoundry.domainlayer.pagedocument.application.info;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** 페이지 이미지 업로드 발급과 관리자 미리보기 · 익명 게시 이미지 조회 Info. 서명 URL · 헤더 · 키 · 바이트를 toString 에 싣지 않는다. */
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

    /**
     * 읽기 임대(관리자 미리보기 · 익명 조회 공용). 바이트(최대 10 MiB)를 쥔 동안 동시 읽기 자리를 잡고 있고, 응답을 다 쓴 쪽이 {@link #close()} 로 돌려준다.
     * 닫기는 한 번만 자리를 돌려준다.
     */
    public static final class Preview implements AutoCloseable {
        private final String contentType;
        private final byte[] bytes;
        private final Runnable release;
        private final AtomicBoolean closed = new AtomicBoolean();

        /** @param contentType 원장에 확정한 MIME — 스토리지 HEAD 의 값을 쓰지 않는다 */
        public Preview(String contentType, byte[] bytes, Runnable release) {
            this.contentType = contentType;
            this.bytes = bytes;
            this.release = release;
        }

        public String contentType() {
            return contentType;
        }

        public byte[] bytes() {
            return bytes;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                release.run();
            }
        }

        @Override
        public String toString() {
            return "Preview[contentType=" + contentType + ", length=" + bytes.length + "]";
        }
    }
}
