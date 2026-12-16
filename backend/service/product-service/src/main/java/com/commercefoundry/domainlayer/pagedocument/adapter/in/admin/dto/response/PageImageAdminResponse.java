package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;

public final class PageImageAdminResponse {
    private PageImageAdminResponse() {
    }

    @Schema(description = "브라우저 PUT 업로드 정보. URL · 헤더를 로그에 남기지 않는다.")
    public record UploadTicket(

        @Schema(description = "확정할 업로드 키 (UUID.확장자)", example = "0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.webp")
        String uploadKey,

        @Schema(description = "서명 업로드 주소")
        String uploadUrl,

        @Schema(description = "HTTP 메서드", example = "PUT")
        String method,

        @Schema(description = "PUT 요청에 그대로 보낼 서명 헤더")
        Map<String, String> headers,

        @Schema(description = "서명 만료 시각 (UTC)")
        Instant expiresAt
    ) {
        public UploadTicket {
            headers = Map.copyOf(headers);
        }

        @Override
        public String toString() {
            return "UploadTicket[redacted]";
        }
    }

    @Schema(description = "페이지 문서 이미지 블록의 assetId 로 쓸 확정 이미지")
    public record Confirmed(

        @Schema(description = "페이지 이미지 자산 아이디 (소문자 UUID, 업로드 키와 다르다)", example = "3c2b1a09-8f7e-4d6c-9b5a-0123456789ab")
        String assetId,

        @Schema(description = "검증한 MIME", example = "image/webp")
        String contentType,

        @Schema(description = "검증한 바이트 수", example = "1024")
        long contentLength
    ) {
    }

    /**
     * 미리보기 본문. JSON 으로 내보내지 않고 컨트롤러가 원장의 MIME 과 바이트로 응답한다. 동시 읽기 자리를 쥐고 있어
     * 컨트롤러가 바이트를 다 쓴 뒤 닫는다.
     */
    @Schema(hidden = true)
    public record Preview(String contentType, byte[] bytes, Runnable release) implements AutoCloseable {
        @Override
        public void close() {
            release.run();
        }

        @Override
        public String toString() {
            return "Preview[contentType=" + contentType + ", length=" + bytes.length + "]";
        }
    }
}
