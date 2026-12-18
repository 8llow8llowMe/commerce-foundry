package com.commercefoundry.domainlayer.product.adapter.in.web.dto.item;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "판매 단위(옵션 조합)")
public record ProductSkuItem(

    @Schema(description = "SKU 아이디", example = "9001")
    String skuId,

    @Schema(description = "옵션 값 아이디. optionGroups 순서로 정렬한다. 옵션이 없는 상품은 빈 배열", example = "[\"5011\", \"5021\"]")
    List<String> optionValueIds,

    @Schema(description = "옵션 추가금 (+5,000원 표기용). currency 를 보낸 요청에서 그 통화로 팔지 않는 SKU 만 null 이다(실제 0 과 다름)", nullable = true)
    MoneyItem additionalPrice,

    @Schema(description = "판매가 = 기본 판매가 + 옵션 추가금 (서버 계산). currency 를 보낸 요청에서 그 통화로 팔지 않는 SKU 만 null 이다", nullable = true)
    MoneyItem salePrice,

    @Schema(description = "판매 상태 — ON_SALE · SOLD_OUT · STOP_SELLING. name/description은 상품과 같은 요청 언어로 표시하며 en 계열 외에는 한국어",
        example = "{\"code\": \"ON_SALE\", \"name\": \"판매중\", \"description\": \"구매할 수 있습니다.\"}")
    CodeNameDescriptionMetadata saleStatus,

    @Schema(description = "currency 로 고른 통화로 파는 SKU 인가 — currency 를 보낸 요청에만 있고, 생략한 요청에는 필드가 없다. "
        + "false 면 가격이 null 이고 그 통화로 고를 수 없다. saleStatus(품절 · 판매 종료)와 별개다", example = "true", nullable = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    Boolean soldInCurrency
) {
}
