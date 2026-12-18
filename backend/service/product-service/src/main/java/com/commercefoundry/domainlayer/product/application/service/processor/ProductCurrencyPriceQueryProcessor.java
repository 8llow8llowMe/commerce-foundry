package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceException;
import com.commercefoundry.domainlayer.product.application.info.ProductCurrencyPricesInfo;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.global.properties.AdditionalCurrencyPricingProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 추가 통화 가격 조회 (#20 B2). 상품 · SKU · 상품 가격행 · SKU 가격행을 한 번씩(4문장) 읽는다.
 *
 * <p>읽기는 {@code PriceBook} 검증을 하지 않는다 — 어긋난 데이터도 열어 볼 수 있다. 깨진 상태의 편집은 500 이며 B7 점검 절차로 복구한다
 * ({@code usd-pricing-guide.md} §4). 상품 가격행이 없는 통화는 싣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ProductCurrencyPriceQueryProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final SkuRepositoryPort skuRepositoryPort;
    private final PriceBookRepositoryPort priceBookRepositoryPort;
    private final AdditionalCurrencyPricingProperties properties;

    /** 꺼져 있으면 409 {@code PRODUCT_PRICE_001}, 없거나 삭제된 상품은 404 {@code PRODUCT_001} 이다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductCurrencyPricesInfo get(long productId) {
        requireEnabled();
        return read(productId);
    }

    /** 플래그를 보지 않는다. 편집 직후 같은 TX 에서 응답을 만들 때 쓴다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductCurrencyPricesInfo read(long productId) {
        Product product = productRepositoryPort.findAllByIdsIncludingHidden(List.of(productId)).stream()
            .filter(found -> !found.isDeleted()).findFirst()
            .orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
        if (product.version() == null) {
            throw new IllegalStateException("저장된 상품의 버전이 없습니다");
        }
        CurrencyCode base = product.salePrice().currency();
        List<Sku> skus = skuRepositoryPort.findAllByProductId(productId).stream().sorted(Comparator.comparingLong(Sku::id)).toList();
        var productPrices = priceBookRepositoryPort.findProductPrices(List.of(productId));
        var skuPrices = priceBookRepositoryPort.findSkuPrices(skus.stream().map(Sku::id).toList());

        Map<CurrencyCode, Map<Long, Money>> additionalByCurrency = new EnumMap<>(CurrencyCode.class);
        for (SkuCurrencyPrice row : skuPrices) {
            additionalByCurrency.computeIfAbsent(row.additionalPrice().currency(), currency -> new HashMap<>()).put(row.skuId(), row.additionalPrice());
        }
        var currencyPrices = productPrices.stream()
            .filter(row -> row.salePrice().currency() != base)
            .sorted(Comparator.comparing(row -> row.salePrice().currency()))
            .map(row -> {
                CurrencyCode currency = row.salePrice().currency();
                Map<Long, Money> additional = additionalByCurrency.getOrDefault(currency, Map.of());
                var skuPricesOfCurrency = skus.stream()
                    .map(sku -> new ProductCurrencyPricesInfo.SkuPrice(sku.id(), additional.get(sku.id())))
                    .toList();
                return new ProductCurrencyPricesInfo.CurrencyPrice(currency, row.salePrice(), row.listPrice(), skuPricesOfCurrency);
            })
            .toList();
        var editable = Arrays.stream(CurrencyCode.values()).filter(currency -> currency != base).toList();
        return new ProductCurrencyPricesInfo(productId, product.version(), base, editable, currencyPrices);
    }

    /** 꺼져 있으면 409 {@code PRODUCT_PRICE_001} 이다. 편집 Processor 도 첫 단계에서 부른다. */
    public void requireEnabled() {
        if (!properties.isAdminEditEnabled()) {
            throw new ProductPriceException(ProductPriceErrorCode.ADMIN_EDIT_DISABLED);
        }
    }
}
