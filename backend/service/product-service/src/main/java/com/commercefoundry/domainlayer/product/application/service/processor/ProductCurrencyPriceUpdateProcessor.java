package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceException;
import com.commercefoundry.domainlayer.product.application.info.ProductCurrencyPricesInfo;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan;
import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan.CurrencyEdit;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceSnapshot;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 추가 통화 가격 병합 편집 (#20 B2, {@code usd-pricing-guide.md} §7-2). 외부 I/O 없이 product-service DB 한 TX 다.
 *
 * <p>순서 — 플래그(409 {@code PRODUCT_PRICE_001}) → 상품(404 {@code PRODUCT_001}) · 버전 대조(409 {@code PRODUCT_010}) → 기준통화 편집 거절
 * (400 {@code PRODUCT_PRICE_002}) → 버전 CAS({@code bumpVersion}, 상품 행 잠금) → 전체 SKU · 소속 검사(400 {@code PRODUCT_PRICE_003}) →
 * 기준통화 행 처리(legacy writer 와 같은 {@link LegacyPriceWriteProcessor#prepare}: LEGACY 는 빠진 행 보완, PRICE_BOOK 은 거절 500) →
 * 가격행 재조회 → 계획(400 {@code PRODUCT_PRICE_004} · {@code 005}) → 삭제 · 추가 · 수정(각각 flush) → 같은 TX 에서 응답 구성.
 *
 * <p>CAS 가 다섯 legacy writer · 가격 backfill 과 같은 상품 행을 먼저 잡으므로 늦은 쪽은 409 다. 유효한 요청은 바뀐 행이 없어도 버전이 1 오른다.
 */
@Component
@RequiredArgsConstructor
public class ProductCurrencyPriceUpdateProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final SkuRepositoryPort skuRepositoryPort;
    private final PriceBookRepositoryPort priceBookRepositoryPort;
    private final LegacyPriceWriteProcessor legacyPrices;
    private final ProductCurrencyPriceQueryProcessor queryProcessor;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    @Transactional(propagation = Propagation.MANDATORY)
    public ProductCurrencyPricesInfo update(ProductCurrencyPricesUpdateCommand command) {
        queryProcessor.requireEnabled();
        long productId = command.productId();
        Product current = product(productId);
        if (current.version() == null || current.version() != command.version()) {
            throw new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT);
        }
        var edits = command.changes().stream().map(ProductCurrencyPriceUpdateProcessor::toEdit).toList();
        try {
            AdditionalCurrencyPricePlan.requireAdditional(current.salePrice().currency(), edits);
            // 상품 행을 잠그고 버전을 올린다. persistence context 를 비우므로 아래는 잠근 뒤의 최신 값을 읽는다.
            productRepositoryPort.bumpVersion(productId, command.version());
            Product locked = product(productId);
            List<Sku> skus = skuRepositoryPort.findAllByProductId(productId);
            Set<Long> skuIds = skus.stream().map(Sku::id).collect(Collectors.toSet());
            AdditionalCurrencyPricePlan.requireOwnSkus(skuIds, edits);

            var snapshot = LegacyPriceSnapshot.of(locked, skus);
            legacyPrices.write(legacyPrices.prepare(snapshot, snapshot));

            var plan = AdditionalCurrencyPricePlan.prepare(productId, locked.salePrice().currency(), snapshot.skuStatuses(),
                priceBookRepositoryPort.findProductPrices(List.of(productId)), priceBookRepositoryPort.findSkuPrices(skuIds), edits,
                snowflakeIdGenerator::generateId);
            if (plan.hasDeletes()) {
                priceBookRepositoryPort.deleteAll(plan.productDeletes(), plan.skuDeletes());
            }
            if (plan.hasInserts()) {
                priceBookRepositoryPort.insertAll(plan.productInserts(), plan.skuInserts());
            }
            if (plan.hasUpdates()) {
                priceBookRepositoryPort.updateAll(plan.productUpdates(), plan.skuUpdates());
            }
        } catch (AdditionalCurrencyPricePlan.Rejection rejection) {
            throw new ProductPriceException(errorCodeOf(rejection.reason()), rejection);
        }
        return queryProcessor.read(productId);
    }

    static ProductPriceErrorCode errorCodeOf(AdditionalCurrencyPricePlan.Reason reason) {
        return switch (reason) {
            case BASE_CURRENCY -> ProductPriceErrorCode.BASE_CURRENCY_NOT_EDITABLE;
            case FOREIGN_SKU -> ProductPriceErrorCode.SKU_NOT_IN_PRODUCT;
            case NO_SUPPORTED_SKU -> ProductPriceErrorCode.NO_SUPPORTED_SKU;
            case PRICE_RULE -> ProductPriceErrorCode.PRICE_RULE_VIOLATED;
        };
    }

    private static CurrencyEdit toEdit(ProductCurrencyPricesUpdateCommand.CurrencyChange change) {
        var pricing = change.pricing();
        if (pricing == null) {
            return CurrencyEdit.remove(change.currency());
        }
        return new CurrencyEdit(change.currency(), pricing.salePrice(), pricing.listPrice(), Map.copyOf(pricing.skuAmounts()),
            Set.copyOf(pricing.removedSkuIds()));
    }

    private Product product(long productId) {
        return productRepositoryPort.findAllByIdsIncludingHidden(List.of(productId)).stream()
            .filter(found -> !found.isDeleted()).findFirst()
            .orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
    }
}
