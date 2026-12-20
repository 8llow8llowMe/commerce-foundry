package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.CategoryPathInfo;
import com.commercefoundry.domainlayer.product.application.info.CustomOrderFieldInfo;
import com.commercefoundry.domainlayer.product.application.info.CustomOrderInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlockInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.info.PreorderInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductImageInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionGroupInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionValueInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductSkuInfo;
import com.commercefoundry.domainlayer.product.application.model.ProductSaleSummary;
import com.commercefoundry.domainlayer.product.application.port.out.PriceSourceSnapshotRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductCustomOrderFieldRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.PriceSourceSnapshotQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.BaseCurrencyPriceProjection;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderField;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.PriceBook;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.domainlayer.product.domain.model.ProductPricing;
import com.commercefoundry.domainlayer.product.domain.model.ProductText;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuStocks;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 고객 상품 상세. 쿼리는 상품 → (Facade 가 부르는 카테고리 전체) → 옵션 그룹 → 옵션 값 → SKU → 재고 → 이미지 → (맞춤 제작일 때만) 입력 항목 → 콘텐츠 블록 · 블록 이미지(#810, 블록이 없으면 블록 한 번)이고,
 * 재고는 그 상품 SKU 아이디의 in 절 한 번, 나머지는 상품 아이디 단건 조건이다. 나누기 · 정렬은 메모리에서 한다.
 *
 * <p>은퇴한 옵션 그룹 · 값과 은퇴 값을 하나라도 쓰는 SKU 는 고객에게 내지 않는다 — 은퇴 그룹의 값은 값 자신이 은퇴하지 않았어도 은퇴로 본다.
 * 판매 가격 · 상태 요약도 남은 SKU 로만 계산한다. 은퇴 행을 거르는 곳은 여기뿐이다 — 서비스 간 SKU 조회는 주문 · 장바구니 줄의 옵션명을 위해 은퇴 값도 읽는다.
 *
 * <p>{@code price-source.mode=PRICE_BOOK} 이면 SKU 다음에 가격 원천 snapshot 을 호출자 TX 안에서 한 번 더 읽는다 — 상품 아이디 하나로 상품 → 전체 SKU →
 * 상품 가격행 → SKU 가격행 최대 4 SELECT(SKU 가 없으면 3), 각각 in 절 한 번이라 N+1 이 없다. Facade 의 REPEATABLE_READ read-only TX 라 앞의 읽기와 한 시점이다.
 * LEGACY(기본)는 snapshot 포트를 부르지 않는다 — 쿼리 · 응답이 전과 같다.
 *
 * <p>고객이 기준통화와 다른 통화를 고르면(#20 C1) 모드와 상관없이 같은 snapshot 을 한 번 읽어 그 통화 가격행으로 계산한다 — {@link #getDetail(Product, List, Locale, CurrencyCode)}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductDetailProcessor {

    private static final String PRICE_SOURCE_SKU_MISMATCH = "SKU_NOT_IN_PROJECTION";
    private static final String PRICE_SOURCE_CURRENCY_MISSING = "CURRENCY_ROW_NOT_IN_PRICE_BOOK";
    private static final String PRICE_SOURCE_FAILURE_MESSAGE = "상품 상세 가격 원천을 사용할 수 없습니다";

    private final ProductRepositoryPort productRepositoryPort;
    private final ProductOptionRepositoryPort productOptionRepositoryPort;
    private final SkuRepositoryPort skuRepositoryPort;
    private final StockRepositoryPort stockRepositoryPort;
    private final ProductImageRepositoryPort productImageRepositoryPort;
    private final ProductCustomOrderFieldRepositoryPort productCustomOrderFieldRepositoryPort;
    private final StoreProperties storeProperties;
    private final PriceSourceSnapshotRepositoryPort priceSourceSnapshotRepositoryPort;
    private final PriceSourceProperties priceSourceProperties;
    private final ProductContentBlockRepositoryPort productContentBlockRepositoryPort;

    /**
     * 고객에게 보이는 상품. 판매 종료 상품도 돌려준다 — 화면은 "판매 종료" 로 보인다.
     *
     * @throws ProductException {@link ProductErrorCode#NOT_FOUND_PRODUCT} — 없거나 숨긴 · 삭제된 상품. 존재를 드러내지 않고 404 다
     */
    public Product getVisibleProduct(long productId) {
        return productRepositoryPort.findVisibleById(productId).orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
    }

    /** 상품별 룩의 기준 상품 확인. 명시 통화는 카드와 같은 판매 조건으로 확인한다. */
    public void requireVisibleProduct(long productId, CurrencyCode currency) {
        if (currency == null) {
            getVisibleProduct(productId);
        } else if (productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(productId), currency).isEmpty()) {
            throw new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT);
        }
    }

    /**
     * @param categoryPath 대표 카테고리 경로 중 메뉴에서 닿는 부분 — 처음 숨긴 카테고리에서 끊긴다 ({@code CategoryProcessor#visiblePathOf} — Facade 가 넘긴다, #164).
     *                     대표 카테고리가 없는 데이터 오류 · 최상위가 숨김이면 빈 목록
     */
    public ProductDetailInfo getDetail(Product product, List<Category> categoryPath) {
        return getDetail(product, categoryPath, Locale.KOREAN);
    }

    public ProductDetailInfo getDetail(Product product, List<Category> categoryPath, Locale locale) {
        return getDetail(product, categoryPath, locale, null);
    }

    /**
     * @param requestedCurrency 고객이 고른 통화({@link StoreCurrencyProcessor#select}). null 이면 통화 미지정 — 지금 경로 그대로이고 응답에 {@code soldInCurrency} 가 없다.
     *                          상품 기준통화와 같으면 미지정과 같은 가격 경로(LEGACY 는 legacy 값, PRICE_BOOK 은 투영)에 모든 SKU 가 {@code soldInCurrency=true} 다.
     *                          다르면 {@link #currencyPrices} — 그 통화 상품 가격행이나 그 통화로 파는 보이는 SKU 가 없으면 404 {@code PRODUCT_001},
     *                          있으면 그 통화로 팔지 않는 SKU 만 가격이 null 이다
     */
    public ProductDetailInfo getDetail(Product product, List<Category> categoryPath, Locale locale, CurrencyCode requestedCurrency) {
        List<OptionGroup> allGroups = productOptionRepositoryPort.findGroupsByProductId(product.id());
        List<OptionValue> allValues = productOptionRepositoryPort.findValuesByProductId(product.id());
        // 은퇴 판정(값 은퇴 또는 그 그룹 은퇴, 같은 상품의 값만)과 아래 명시 통화 404 판정은 목록 SQL ProductCustomRepositoryImpl#soldIn 에도 있다 — 둘을 함께 고친다(#20 C2)
        Set<Long> retiredValueIds = retiredValueIds(allGroups, allValues);
        List<OptionGroup> groups = allGroups.stream().filter(group -> !group.isRetired()).toList();
        List<OptionValue> values = allValues.stream().filter(value -> !retiredValueIds.contains(value.id())).toList();
        List<Sku> visibleSkus = skuRepositoryPort.findAllByProductId(product.id()).stream()
            .filter(sku -> sku.optionKey().valueIds().stream().noneMatch(retiredValueIds::contains))
            .toList();
        if (requestedCurrency != null && requestedCurrency != product.salePrice().currency()) {
            return assemble(product, categoryPath, locale, groups, values, visibleSkus, currencyPrices(product, visibleSkus, requestedCurrency));
        }
        PricedSource priced = priceSourceProperties.mode() == PriceSourceProperties.Mode.PRICE_BOOK
            ? priceBookSource(product, visibleSkus)
            : new PricedSource(product, visibleSkus);
        CurrencyPrices explicit = requestedCurrency == null ? null : CurrencyPrices.ofBase(priced.product(), priced.skus());
        return assemble(priced.product(), categoryPath, locale, groups, values, priced.skus(), explicit);
    }

    /**
     * 가격이 정해진 상품 · SKU 로 응답 정보를 조립한다. 재고 · 이미지 · (맞춤 제작이면) 입력 항목은 여기서 읽는다.
     *
     * @param explicit 명시 통화 가격. null 이면 통화 미지정 — 상품 · SKU 의 가격을 그대로 쓴다. 있으면 상단 판매가 · 정가 · 할인율 · 판매 상태를
     *                 그 통화로 파는 SKU 만으로 같은 규칙({@link ProductSaleSummary#ofSkuPrices})에 넣어 계산하고, SKU 마다 그 통화 가격과 {@code soldInCurrency} 를 싣는다
     */
    private ProductDetailInfo assemble(
        Product product, List<Category> categoryPath, Locale locale, List<OptionGroup> groups, List<OptionValue> values, List<Sku> skus,
        CurrencyPrices explicit
    ) {
        SkuStocks stocks = SkuStocks.of(stockRepositoryPort.findAllBySkuIds(skus.stream().map(Sku::id).toList()));
        List<ProductImage> images = productImageRepositoryPort.findAllByProductId(product.id());

        ProductSaleSummary summary = explicit == null
            ? ProductSaleSummary.ofSkus(product.saleStatus(), product.salePrice(), product.listPrice(), skus, stocks)
            : ProductSaleSummary.ofSkuPrices(product.saleStatus(), explicit.salePrice(), explicit.listPrice(), explicit.soldSkuPrices(skus), stocks);
        Map<Long, List<OptionValue>> valuesByGroupId = values.stream()
            .collect(Collectors.groupingBy(OptionValue::optionGroupId, LinkedHashMap::new, Collectors.toList()));

        return ProductDetailInfo.builder()
            .productId(product.id())
            .name(ProductText.select(locale, product.name(), product.nameEn()))
            .summary(ProductText.select(locale, product.summary(), product.summaryEn()))
            .categoryPath(categoryPath.stream().map(category -> new CategoryPathInfo(category.id(), category.name())).toList())
            .thumbnail(thumbnailOf(images))
            .images(galleryOf(images))
            .descriptionHtml(ProductText.select(locale, product.descriptionHtml(), product.descriptionHtmlEn()))
            .salePrice(summary.salePrice())
            .listPrice(summary.listPrice())
            .discountRate(summary.discountRate())
            .saleStatus(summary.saleStatus())
            .maxQuantityPerOrder(product.maxQuantityPerOrder())
            .optionGroups(groups.stream().map(group -> toGroupInfo(group, valuesByGroupId.getOrDefault(group.id(), List.of()), locale)).toList())
            .skus(toSkuInfos(product, skus, stocks, optionValueRanks(groups, valuesByGroupId), explicit))
            .customOrder(customOrderOf(product))
            .preorder(preorderOf(product))
            .contentBlocks(contentBlocksOf(product, images, locale))
            .build();
    }

    /**
     * 상세 콘텐츠 블록 (#810) — 상품 단위로 한 번 읽고(블록 · 블록 이미지 최대 2회), 블록 이미지는 위에서 읽은 상품 미디어로 푼다(추가 조회 없음).
     * 기능 플래그가 없다 — 블록이 없는 상품은 빈 목록이라 화면이 지금 구성 그대로다.
     */
    private List<ProductContentBlockInfo> contentBlocksOf(Product product, List<ProductImage> images, Locale locale) {
        return productContentBlockRepositoryPort.findAllByProductId(product.id()).stream()
            .map(block -> ProductContentBlockInfo.of(block, images, locale))
            .toList();
    }

    /**
     * PRICE_BOOK 모드 — 호출자(Facade) TX에 참여해 같은 시점의 가격 원천을 읽고, 투영의 기준통화 판매가 · 정가와 SKU 추가금을 응답 계산에 쓴다.
     * 상품의 비가격 필드는 이미 읽은 값을 그대로 두고, SKU 는 같은 TX 시점에 읽은 투영 SKU(추가금만 가격행 값)를 쓴다. 가격행 누락 · drift · snapshot 실패와,
     * 상세가 읽은 SKU 가 투영에 없는 경우는 모두 고정 내부 오류다 — 원인 · 원문 · ID · 금액 없이 전역 처리기의 500 {@code COMMON_000} 으로 끝난다(#20 D7).
     */
    private PricedSource priceBookSource(Product product, List<Sku> visibleSkus) {
        BaseCurrencyPriceProjection projection;
        try {
            projection = PriceSourceSnapshotResolver.resolve(
                priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(product.id()))).getFirst();
        } catch (PriceSourceSnapshotReadException exception) {
            throw priceSourceFailure(exception.reason().name());
        } catch (PriceSourceSnapshotResolver.ResolutionException exception) {
            throw priceSourceFailure(exception.reason().name());
        }
        // 투영 SKU 는 같은 시점에 읽은 SKU 에 가격행 추가금만 넣은 것이다. 상세가 고른 SKU(은퇴 제외) 순서대로 꺼내 쓴다.
        Map<Long, Sku> projectedById = new HashMap<>();
        projection.skus().forEach(sku -> projectedById.put(sku.id(), sku));
        List<Sku> pricedSkus = new ArrayList<>(visibleSkus.size());
        for (Sku sku : visibleSkus) {
            Sku projected = projectedById.get(sku.id());
            if (projected == null) {
                throw priceSourceFailure(PRICE_SOURCE_SKU_MISMATCH);
            }
            pricedSkus.add(projected);
        }
        Product priced = product.withPricing(projection.product().salePrice(), projection.product().listPrice());
        return new PricedSource(priced, List.copyOf(pricedSkus));
    }

    /** 운영자용 정제 로그는 사유 이름 한 줄뿐이다. 예외에는 메시지 고정 · cause 없음 — 전역 처리기 로그(타입 · 스택)에도 원문이 실리지 않는다. */
    private static IllegalStateException priceSourceFailure(String reason) {
        log.warn("price source unavailable for product detail. reason={}", reason);
        return new IllegalStateException(PRICE_SOURCE_FAILURE_MESSAGE);
    }

    /** 응답 계산에 쓸 가격이 반영된 상품 · SKU. LEGACY 는 읽은 값 그대로다. */
    private record PricedSource(Product product, List<Sku> skus) {
    }

    /**
     * 기준통화와 다른 명시 통화(#20 C1) — 모드(LEGACY · PRICE_BOOK)와 상관없이 호출자(Facade) TX 에 참여한 snapshot 을 한 번 읽는다(최대 4 SELECT, N+1 없음).
     * 그 통화 상품 가격행이 없으면 해석 전에 404 {@code PRODUCT_001} 이다 — 기준통화 행이 아직 없는 이행 전(backfill 전) 상품도 여기서 404 로 끝나 500 이 되지 않는다.
     * 있으면 {@link PriceSourceSnapshotResolver#resolve} 로 전체 통화 불변식과 legacy drift 를 검증한 뒤 {@link PriceBook#skuSalePrice} 로 SKU 판매가를 얻는다
     * (빈 값 = 그 통화로 팔지 않음). 읽기 · 해석 실패와 상세 SKU 가 가격 원천에 없음은 기준통화 PRICE_BOOK 경로와 같은 고정 내부 오류(500 {@code COMMON_000})다.
     * 상세에 보이는 SKU(은퇴 제외) 중 그 통화로 파는 SKU 가 하나도 없으면 — 상품 가격행만 있고 SKU 행이 0개이거나 은퇴 옵션 SKU 만 지원 — 역시 404 다.
     * "그 통화로 팔지 않음" 을 판매 종료와 섞지 않는다. 파는 SKU 가 있으면 그 SKU 들이 모두 판매 중지 · 품절이어도 200 이고 상단은 실제 상태다.
     * SKU 판매 상태 · 비가격 필드는 상세가 이미 읽은 값을 쓴다.
     */
    private CurrencyPrices currencyPrices(Product product, List<Sku> visibleSkus, CurrencyCode currency) {
        PriceSourceSnapshotQueryResult snapshot;
        try {
            snapshot = priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(product.id()));
        } catch (PriceSourceSnapshotReadException exception) {
            throw priceSourceFailure(exception.reason().name());
        }
        boolean hasCurrencyRow = snapshot.productPrices().stream()
            .anyMatch(row -> row.productId() == product.id() && row.salePrice().currency() == currency);
        if (!hasCurrencyRow) {
            throw new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT);
        }
        PriceBook book;
        try {
            book = PriceSourceSnapshotResolver.resolve(snapshot).getFirst().priceBook();
        } catch (PriceSourceSnapshotResolver.ResolutionException exception) {
            throw priceSourceFailure(exception.reason().name());
        }
        ProductCurrencyPrice productPrice = book.productPrices().stream()
            .filter(row -> row.salePrice().currency() == currency)
            .findFirst()
            .orElseThrow(() -> priceSourceFailure(PRICE_SOURCE_CURRENCY_MISSING));
        Map<Long, Money> additionalBySku = new HashMap<>();
        for (SkuCurrencyPrice row : book.skuPrices()) {
            if (row.additionalPrice().currency() == currency) {
                additionalBySku.put(row.skuId(), row.additionalPrice());
            }
        }
        Map<Long, Money> saleBySku = new HashMap<>();
        for (Sku sku : visibleSkus) {
            if (!book.skuStatuses().containsKey(sku.id())) {
                throw priceSourceFailure(PRICE_SOURCE_SKU_MISMATCH);
            }
            book.skuSalePrice(sku.id(), currency).ifPresent(salePrice -> saleBySku.put(sku.id(), salePrice));
        }
        // 같은 판정(상품 가격행 + 보이는 SKU 중 그 통화 SKU 가격행 하나 이상)을 명시 통화 목록이 SQL 로 한다 — ProductCustomRepositoryImpl#soldIn 과 함께 고친다
        if (saleBySku.isEmpty()) {
            throw new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT);
        }
        additionalBySku.keySet().retainAll(saleBySku.keySet());
        return new CurrencyPrices(productPrice.salePrice(), productPrice.listPrice(), additionalBySku, saleBySku);
    }

    /**
     * 명시 통화 가격 — 상품 기본 판매가 · 정가와, 그 통화로 파는 SKU 의 추가금 · 판매가. 맵에 없는 SKU 가 그 통화로 팔지 않는 SKU 다.
     */
    private record CurrencyPrices(Money salePrice, Money listPrice, Map<Long, Money> additionalBySku, Map<Long, Money> saleBySku) {

        /** 기준통화를 명시한 요청 — 미지정 경로가 정한 상품 · SKU 가격을 그대로 쓴다. 기준통화 추가금은 모든 SKU 에 있다. */
        static CurrencyPrices ofBase(Product product, List<Sku> skus) {
            Map<Long, Money> additional = new HashMap<>();
            Map<Long, Money> sale = new HashMap<>();
            for (Sku sku : skus) {
                additional.put(sku.id(), sku.additionalPrice());
                sale.put(sku.id(), ProductPricing.skuSalePrice(product.salePrice(), sku.additionalPrice()));
            }
            return new CurrencyPrices(product.salePrice(), product.listPrice(), additional, sale);
        }

        boolean sells(long skuId) {
            return saleBySku.containsKey(skuId);
        }

        /** 상단 요약에 넣을 SKU 가격 — 그 통화로 파는 SKU 만, 그 통화 추가금과 실제 판매 상태. SKU 모델에 다른 통화 금액을 끼우지 않는다. */
        Map<Long, ProductPricing.SkuPrice> soldSkuPrices(List<Sku> skus) {
            Map<Long, ProductPricing.SkuPrice> prices = new LinkedHashMap<>();
            for (Sku sku : skus) {
                if (sells(sku.id())) {
                    prices.put(sku.id(), new ProductPricing.SkuPrice(additionalBySku.get(sku.id()), sku.saleStatus()));
                }
            }
            return prices;
        }
    }

    /**
     * 고객에게 내지 않는 옵션 값 — 은퇴한 값과 은퇴한 그룹의 값. 상품의 값 목록에 없는 아이디(데이터 오류)는 은퇴로 보지 않는다 —
     * 그 SKU 는 지금처럼 남기고 {@link #orderedOptionValueIds} 가 경고를 남긴다.
     */
    private static Set<Long> retiredValueIds(List<OptionGroup> groups, List<OptionValue> values) {
        Set<Long> retiredGroupIds = groups.stream().filter(OptionGroup::isRetired).map(OptionGroup::id).collect(Collectors.toSet());
        return values.stream()
            .filter(value -> value.isRetired() || retiredGroupIds.contains(value.optionGroupId()))
            .map(OptionValue::id)
            .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 상세 갤러리 — 갤러리 이미지와, 영상 플래그가 켜졌을 때만 영상. 포트가 유형을 가리지 않고 노출 순서 → 아이디 오름차순으로 주므로 거르기만 한다.
     * 유니크 키가 유형별 순서라 이미지와 영상의 순서가 같을 수 있는데, 그때도 아이디 순이라 결과는 매번 같다.
     * 플래그가 꺼지면 영상 데이터는 그대로 두고 응답에서만 뺀다.
     */
    private List<ProductImageInfo> galleryOf(List<ProductImage> images) {
        boolean productVideo = storeProperties.features().productVideo();
        return images.stream()
            .filter(image -> image.imageType() == ImageType.GALLERY || (productVideo && image.imageType().isVideo()))
            .map(ProductImageInfo::from)
            .toList();
    }

    /**
     * 대표 이미지는 상품당 최대 1건이다. 이미지는 노출 순서 → 아이디 오름차순으로 읽으므로 데이터 오류로 둘 이상이면 앞의 것이다.
     * THUMBNAIL 만 본다 — 갤러리 이미지 · 영상은 대표 이미지가 없어도 대신 쓰지 않는다.
     */
    private static ProductImageInfo thumbnailOf(List<ProductImage> images) {
        return images.stream()
            .filter(image -> image.imageType() == ImageType.THUMBNAIL)
            .findFirst()
            .map(ProductImageInfo::from)
            .orElse(null);
    }

    private static ProductOptionGroupInfo toGroupInfo(OptionGroup group, List<OptionValue> values, Locale locale) {
        List<ProductOptionValueInfo> valueInfos = values.stream()
            .map(value -> new ProductOptionValueInfo(value.id(), ProductText.select(locale, value.name(), value.nameEn()), value.displayOrder()))
            .toList();
        return new ProductOptionGroupInfo(group.id(), ProductText.select(locale, group.name(), group.nameEn()), group.displayOrder(), valueInfos);
    }

    /**
     * 옵션 값 아이디 → 화면 순번. 그룹을 (노출 순서, 아이디) 순으로 돌며 그 안의 값을 차례로 센다 — 그룹 순이 먼저다.
     * 포트가 그룹 · 값을 모두 노출 순서 → 아이디 오름차순으로 주므로 다시 정렬하지 않는다.
     */
    private static Map<Long, Integer> optionValueRanks(List<OptionGroup> groups, Map<Long, List<OptionValue>> valuesByGroupId) {
        Map<Long, Integer> ranks = new HashMap<>();
        for (OptionGroup group : groups) {
            for (OptionValue value : valuesByGroupId.getOrDefault(group.id(), List.of())) {
                ranks.put(value.id(), ranks.size());
            }
        }
        return ranks;
    }

    private static List<ProductSkuInfo> toSkuInfos(
        Product product, List<Sku> skus, SkuStocks stocks, Map<Long, Integer> optionValueRanks, CurrencyPrices explicit
    ) {
        return skus.stream()
            .map(sku -> {
                List<Long> optionValueIds = orderedOptionValueIds(sku, optionValueRanks);
                SaleAvailability saleStatus = SaleAvailability.ofSku(product.saleStatus(), sku.saleStatus(), stocks.snapshotOf(sku.id()));
                if (explicit == null) {
                    return new ProductSkuInfo(
                        sku.id(), optionValueIds, sku.additionalPrice(), ProductPricing.skuSalePrice(product.salePrice(), sku.additionalPrice()), saleStatus);
                }
                return new ProductSkuInfo(sku.id(), optionValueIds, explicit.additionalBySku().get(sku.id()), explicit.saleBySku().get(sku.id()),
                    saleStatus, explicit.sells(sku.id()));
            })
            .toList();
    }

    /**
     * 조합 키의 값 아이디를 옵션 그룹 순으로 다시 놓는다 — 화면은 이 순서로 고른 옵션과 SKU 를 맞춘다.
     * 상품의 옵션 값 목록에 없는 아이디(데이터 오류)는 키 순서 그대로 뒤에 붙이고 경고를 남긴다. 화면이 그 SKU 를 고를 수 없을 뿐 응답은 실패시키지 않는다.
     */
    private static List<Long> orderedOptionValueIds(Sku sku, Map<Long, Integer> optionValueRanks) {
        List<Long> known = new ArrayList<>();
        List<Long> unknown = new ArrayList<>();
        for (Long valueId : sku.optionKey().valueIds()) {
            if (optionValueRanks.containsKey(valueId)) {
                known.add(valueId);
            } else {
                log.warn("sku option value missing. skuId={}, optionValueId={}", sku.id(), valueId);
                unknown.add(valueId);
            }
        }
        known.sort(Comparator.comparing(optionValueRanks::get));
        known.addAll(unknown);
        return known;
    }

    /** 스토어 기능 플래그와 상품 설정이 모두 켜졌을 때만 만든다. 그 밖에는 입력 항목을 읽지 않는다. */
    private CustomOrderInfo customOrderOf(Product product) {
        if (!storeProperties.features().customOrder() || !product.customOrder()) {
            return null;
        }
        List<CustomOrderFieldInfo> fields = productCustomOrderFieldRepositoryPort.findAllByProductId(product.id()).stream()
            .map(ProductDetailProcessor::toFieldInfo)
            .toList();
        return new CustomOrderInfo(product.customOrderNotice(), product.customOrderLeadTimeDays(), fields);
    }

    /** 스토어 기능 플래그와 상품 설정이 모두 켜졌을 때만 만든다. 발송 예정일이 없으면 날짜만 null 이다("발송일 추후 안내"). */
    private PreorderInfo preorderOf(Product product) {
        if (!storeProperties.features().preorder() || !product.preorder()) {
            return null;
        }
        return new PreorderInfo(product.expectedShipDate());
    }

    private static CustomOrderFieldInfo toFieldInfo(CustomOrderField field) {
        return CustomOrderFieldInfo.builder()
            .fieldKey(field.fieldKey())
            .label(field.label())
            .inputType(field.inputType())
            .unit(field.unit())
            .required(field.required())
            .min(field.minValue())
            .max(field.maxValue())
            .step(field.stepValue())
            .helpText(field.helpText())
            .build();
    }
}
