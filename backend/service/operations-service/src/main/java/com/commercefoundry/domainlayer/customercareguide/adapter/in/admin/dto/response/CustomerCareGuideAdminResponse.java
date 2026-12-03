package com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record CustomerCareGuideAdminResponse(
    @Schema(description = "고객 안내 언어", allowableValues = {"ko", "en"})
    String locale,

    @Schema(description = "편집 버전, 미등록은 null")
    Long version,

    @Schema(description = "최신 초안, 미등록은 null")
    Draft draft,

    @Schema(description = "현재 게시본, 미게시 또는 미등록은 null")
    Published published
) {
    public record Draft(
        @Schema(description = "배송 기간 초안 평문")
        String deliveryPeriodText,

        @Schema(description = "교환·반품 초안 평문")
        String exchangeReturnText
    ) {}

    public record Published(
        @Schema(description = "배송 기간 게시본 평문")
        String deliveryPeriodText,

        @Schema(description = "교환·반품 게시본 평문")
        String exchangeReturnText,

        @Schema(description = "현재 게시 시각")
        Instant publishedAt
    ) {}
}
