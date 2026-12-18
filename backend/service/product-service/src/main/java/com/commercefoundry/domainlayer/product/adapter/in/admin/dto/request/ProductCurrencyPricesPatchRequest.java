package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request.SkuBulkUpdateRequest.IntegerLongDeserializer;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductEditValidationMessage;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceValidationMessage;
import com.commercefoundry.shared.commerce.CurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * 추가 통화 가격 병합 편집 (#20 B2). 배열이 아니라 맵인 이유 — 배열 항목은 필드 생략과 null 을 구분하지 못해, 빠진 값이 삭제로 읽힌다.
 * 맵은 빠진 키가 보존이고 null 값이 삭제다. 금액은 통화의 최소 화폐 단위 정수이고 소수는 역직렬화에서 거절한다(400 {@code PRODUCT_100}).
 */
@Schema(description = "추가 통화 가격 병합 편집. 키가 없는 통화 · SKU 는 그대로 두고, 값이 null 이면 지운다",
    example = "{\"version\":7,\"currencyPrices\":{\"USD\":{\"salePrice\":1237,\"listPrice\":null,"
        + "\"skuAdditionalAmounts\":{\"4611686018427387905\":0,\"4611686018427387906\":350,\"4611686018427387907\":null}}}}")
public record ProductCurrencyPricesPatchRequest(

    @Schema(description = "조회에서 받은 상품 버전", requiredMode = Schema.RequiredMode.REQUIRED, example = "7")
    @NotNull(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    @PositiveOrZero(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    @JsonDeserialize(using = IntegerLongDeserializer.class)
    Long version,

    @Schema(description = "통화 코드(기준통화 밖) → 통화 가격. 키가 없는 통화는 그대로 두고, null 이면 그 통화의 상품 가격과 SKU 추가금을 모두 지운다",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = ProductPriceValidationMessage.CURRENCY_PRICES)
    @Size(min = 1, message = ProductPriceValidationMessage.CURRENCY_PRICES)
    Map<CurrencyCode, @Valid CurrencyPrice> currencyPrices
) {

    /** 맵 값 null 을 통화 삭제 · SKU 삭제로 나눈다. 통화는 enum 순서로 고정한다. */
    public ProductCurrencyPricesUpdateCommand toCommand(long productId, long actorMemberId) {
        var changes = currencyPrices.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> new ProductCurrencyPricesUpdateCommand.CurrencyChange(entry.getKey(),
                entry.getValue() == null ? null : entry.getValue().toPricing()))
            .toList();
        return new ProductCurrencyPricesUpdateCommand(productId, version, actorMemberId, changes);
    }

    @Schema(description = "한 통화의 상품 가격과 SKU 추가금")
    public record CurrencyPrice(

        @Schema(description = "기본 판매가 (최소 화폐 단위 정수 0~100000000 — USD 는 센트)", requiredMode = Schema.RequiredMode.REQUIRED, example = "1237")
        @NotNull(message = ProductPriceValidationMessage.SALE_PRICE)
        @PositiveOrZero(message = ProductPriceValidationMessage.SALE_PRICE)
        @Max(value = MAX_AMOUNT, message = ProductPriceValidationMessage.SALE_PRICE)
        @JsonDeserialize(using = IntegerLongDeserializer.class)
        Long salePrice,

        @Schema(description = "정가 (최소 화폐 단위 정수). 생략 · null 이면 정가 없음. 판매가보다 커야 한다", nullable = true, example = "1500")
        @PositiveOrZero(message = ProductPriceValidationMessage.LIST_PRICE)
        @Max(value = MAX_AMOUNT, message = ProductPriceValidationMessage.LIST_PRICE)
        @JsonDeserialize(using = IntegerLongDeserializer.class)
        Long listPrice,

        @Schema(description = "SKU 아이디 → 이 통화 추가금(최소 화폐 단위 정수 0~100000000). 키가 없는 SKU 는 그대로, null 은 이 통화에서 팔지 않음, 0 은 실제 0. "
            + "생략 · null 이면 SKU 를 바꾸지 않는다. 판매중 SKU 하나는 추가금이 0 이어야 한다", nullable = true)
        @Size(max = 100, message = ProductPriceValidationMessage.SKU_AMOUNTS)
        @JsonDeserialize(contentUsing = IntegerLongDeserializer.class)
        Map<@Positive(message = ProductPriceValidationMessage.SKU_AMOUNTS) Long,
            @PositiveOrZero(message = ProductPriceValidationMessage.SKU_AMOUNT) @Max(value = MAX_AMOUNT, message = ProductPriceValidationMessage.SKU_AMOUNT) Long>
            skuAdditionalAmounts
    ) {

        /** 금액 상한 — 기준통화 판매가 · 추가금과 같다({@code ProductCreateRequest.MoneyRequest}). */
        static final long MAX_AMOUNT = 100_000_000L;

        ProductCurrencyPricesUpdateCommand.Pricing toPricing() {
            var amounts = new HashMap<Long, Long>();
            var removed = new HashSet<Long>();
            if (skuAdditionalAmounts != null) {
                skuAdditionalAmounts.forEach((skuId, amount) -> {
                    if (amount == null) {
                        removed.add(skuId);
                    } else {
                        amounts.put(skuId, amount);
                    }
                });
            }
            return new ProductCurrencyPricesUpdateCommand.Pricing(salePrice, listPrice, amounts, removed);
        }
    }
}
