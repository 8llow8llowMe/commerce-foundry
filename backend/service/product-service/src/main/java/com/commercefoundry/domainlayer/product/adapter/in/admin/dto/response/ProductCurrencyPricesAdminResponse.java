package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "추가 통화 가격 (#20 B2). 기준통화 금액은 싣지 않는다 — 정본은 어드민 상품 상세의 판매가 · SKU 추가금이다")
public record ProductCurrencyPricesAdminResponse(

    @Schema(description = "상품 아이디", example = "4611686018427387904")
    String productId,

    @Schema(description = "상품 버전 — 다음 편집(이 API · 다른 상품 편집)에 보낸다. 편집하면 바뀐 행이 없어도 1 오른다", example = "8")
    long version,

    @Schema(description = "상품 기준통화. 이 API 로 편집할 수 없다", example = "KRW")
    String baseCurrency,

    @Schema(description = "이 API 로 편집할 수 있는 통화(기준통화 밖 전부). 화면의 통화 목록은 이 값으로 정한다", example = "[\"USD\"]")
    List<String> editableCurrencies,

    @Schema(description = "가격이 등록된 추가 통화. 등록하지 않은 통화는 없다")
    List<CurrencyPrice> currencyPrices
) {

    @Builder
    @Schema(description = "한 통화의 상품 가격과 SKU 별 추가금")
    public record CurrencyPrice(

        @Schema(description = "통화 코드", example = "USD")
        String currency,

        @Schema(description = "기본 판매가 (최소 화폐 단위 — USD 는 센트)")
        MoneyItem salePrice,

        @Schema(description = "정가. 없으면 null", nullable = true)
        MoneyItem listPrice,

        @Schema(description = "판매 중지 · 은퇴를 포함한 전체 SKU (아이디 오름차순)")
        List<SkuPrice> skus
    ) {
    }

    @Builder
    @Schema(description = "SKU 의 이 통화 추가금")
    public record SkuPrice(

        @Schema(description = "SKU 아이디", example = "4611686018427387905")
        String skuId,

        @Schema(description = "이 통화로 판매하도록 등록됐다. false 면 이 통화로 팔지 않는다(additionalPrice 는 null)")
        boolean registered,

        @Schema(description = "추가금 (최소 화폐 단위). 등록하지 않았으면 null — 실제 0 과 구분한다", nullable = true)
        MoneyItem additionalPrice
    ) {
    }
}
