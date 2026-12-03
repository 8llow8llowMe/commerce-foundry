package com.commercefoundry.domainlayer.customercareguide.adapter.in.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CustomerCareGuideWebResponse(
    @Schema(description = "게시본 언어", allowableValues = {"ko", "en"})
    String locale,

    @Schema(description = "배송 기간 안내 평문. 등록하지 않은 항목은 응답에서 생략")
    String deliveryPeriodText,

    @Schema(description = "교환·반품 안내 평문. 등록하지 않은 항목은 응답에서 생략")
    String exchangeReturnText,

    @Schema(description = "현재 게시 시각")
    Instant publishedAt
) {}
