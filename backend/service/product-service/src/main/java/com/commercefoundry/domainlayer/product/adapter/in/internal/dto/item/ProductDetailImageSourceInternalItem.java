package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "상품 본문의 외부 이미지 출처 한 건")
public record ProductDetailImageSourceInternalItem(

    @Schema(description = "앞뒤 공백을 지운 원본 주소(UTF-8)의 SHA-256, 소문자 16진수. 교체 요청의 승인이 이 값으로 원본을 가리킨다",
        example = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08")
    String sourceSha256,

    @Schema(description = "원본 주소 (https, 2048자 이하). 로그 · 작업 결과에 남기지 않는다", example = "https://images.example.com/detail/1.jpg")
    String source
) {

    @Override
    public String toString() {
        return "ProductDetailImageSourceInternalItem[redacted]";
    }
}
