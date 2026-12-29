package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class MultipartUploadResponse {

    private MultipartUploadResponse() {
    }

    public record Created(Session session, boolean created) {
    }

    public record Session(
        @Schema(description = "업로드 세션 UUID")
        String sessionId,

        @Schema(description = "세션 상태. UPLOADED는 조립된 파일을 비공개 격리 공간에 보관 중이라는 뜻이다.")
        String status,

        @Schema(description = "세션 생성 시 선언한 파일 MIME")
        String contentType,

        @Schema(description = "선언한 파일 전체 크기(바이트)")
        long contentLength,

        @Schema(description = "마지막 조각을 제외한 조각 크기(바이트)")
        long partSize,

        @Schema(description = "파일 전송에 필요한 조각 수")
        int partCount,

        @Schema(description = "새 조각을 전송하거나 완료할 수 있는 세션 만료 시각")
        Instant expiresAt,

        @Schema(description = "검사 결과. 처리 전에는 null이고, READY는 비공개 승인본 검증 완료, REJECTED는 격리 유지다.",
            allowableValues = {"READY", "REJECTED"}, nullable = true)
        String scanStatus
    ) {
    }

    public record UploadedParts(
        @Schema(description = "다시 전송하지 않아도 되는 조각 목록")
        List<UploadedPart> parts
    ) {
    }

    public record UploadedPart(
        @Schema(description = "조각 번호(1부터 시작)", example = "1")
        int partNumber,

        @Schema(description = "저장된 조각 크기(바이트)")
        long contentLength,

        @Schema(description = "완료 요청에 사용할 조각 ETag")
        String etag,

        @Schema(description = "세션에 고정된 조각의 Base64 SHA-256 체크섬")
        String checksumSha256
    ) {
    }

    public record PartTicket(
        @Schema(description = "이 주소로 전송하는 조각 번호")
        int partNumber,

        @Schema(description = "전송해야 하는 조각 크기(바이트)")
        long contentLength,

        @Schema(description = "업로드 요청 메서드", example = "PUT")
        String method,

        @Schema(description = "한 조각만 전송할 수 있는 임시 주소. 로그에 남기지 않는다.")
        String uploadUrl,

        @Schema(description = "전송 시 그대로 실을 서명 헤더")
        Map<String, String> headers,

        @Schema(description = "주소 만료 시각")
        Instant expiresAt
    ) {

        @Override
        public String toString() {
            return "PartTicket[partNumber=" + partNumber + ", contentLength=" + contentLength + ", expiresAt=" + expiresAt + "]";
        }
    }
}
