package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "저장된 상세 이미지 확인 주소")
public record Cafe24DetailImageReviewResponse(

    @Schema(description = "가져오기 작업 아이디", example = "4611686018427387905")
    String transferJobId,

    @Schema(description = "주소 만료 시각. 발급한 때부터 최대 60초이고, 지나면 다시 발급받는다", example = "2026-12-03T03:01:00Z")
    Instant expiresAt,

    @Schema(description = "반영하도록 고를 수 있는 이미지 전부")
    List<Image> images
) {

    @Override
    public String toString() {
        return "Cafe24DetailImageReviewResponse[transferJobId=" + transferJobId + ", images=" + images.size() + "]";
    }

    @Schema(name = "Cafe24DetailImageReviewImage", description = "저장된 이미지 한 장")
    public record Image(

        @Schema(description = "본문에 적힌 원본 주소의 SHA-256. 결과 파일의 항목과 맞춰 보고, 고른 이미지의 값을 반영 요청에 싣는다",
            example = "0000000000000000000000000000000000000000000000000000000000000001")
        String sourceSha256,

        @Schema(description = "이미지 MIME", example = "image/jpeg", allowableValues = {"image/jpeg", "image/png", "image/webp"})
        String contentType,

        @Schema(description = "비공개 이미지를 여는 단기 서명 주소. 저장하거나 로그 · 분석 도구에 전달하지 않는다",
            example = "https://staging.example.com/synthetic-signed-image")
        String url
    ) {

        @Override
        public String toString() {
            return "Image[redacted]";
        }
    }
}
