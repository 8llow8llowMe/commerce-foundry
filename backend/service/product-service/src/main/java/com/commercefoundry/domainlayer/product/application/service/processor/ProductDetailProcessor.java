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
import com.commercefoundry.domainlayer.product.domain.model.BaseCurrencyPriceProjection;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderField;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.domainlayer.product.domain.model.ProductPricing;
import com.commercefoundry.domainlayer.product.domain.model.ProductText;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuStocks;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.global.properties.StoreProperties;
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
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductDetailProcessor {

    private static final String PRICE_SOURCE_SKU_MISMATCH = "SKU_NOT_IN_PROJECTION";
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

    /**
     * @param categoryPath 대표 카테고리 경로 중 메뉴에서 닿는 부분 — 처음 숨긴 카테고리에서 끊긴다 ({@code CategoryProcessor#visiblePathOf} — Facade 가 넘긴다, #164).
     *                     대표 카테고리가 없는 데이터 오류 · 최상위가 숨김이면 빈 목록
     */
    public ProductDetailInfo getDetail(Product product, List<Category> categoryPath) {
        return getDetail(product, categoryPath, Locale.KOREAN);
    }

    public ProductDetailInfo getDetail(Product product, List<Category> categoryPath, Locale locale) {
        List<OptionGroup> allGroups = productOptionRepositoryPort.findGroupsByProductId(product.id());
        List<OptionValue> allValues = productOptionRepositoryPort.findValuesByProductId(product.id());
        Set<Long> retiredValueIds = retiredValueIds(allGroups, allValues);
        List<OptionGroup> groups = allGroups.stream().filter(group -> !group.isRetired()).toList();
        List<OptionValue> values = allValues.stream().filter(value -> !retiredValueIds.contains(value.id())).toList();
        List<Sku> visibleSkus = skuRepositoryPort.findAllByProductId(product.id()).stream()
            .filter(sku -> sku.optionKey().valueIds().stream().noneMatch(retiredValueIds::contains))
            .toList();
        PricedSource priced = priceSourceProperties.mode() == PriceSourceProperties.Mode.PRICE_BOOK
            ? priceBookSource(product, visibleSkus)
            : new PricedSource(product, visibleSkus);
        return assemble(priced.product(), categoryPath, locale, groups, values, priced.skus());
    }

    /** 가격이 정해진 상품 · SKU 로 응답 정보를 조립한다. 재고 · 이미지 · (맞춤 제작이면) 입력 항목은 여기서 읽는다. */
    private ProductDetailInfo assemble(
        Product product, List<Category> categoryPath, Locale locale, List<OptionGroup> groups, List<OptionValue> values, List<Sku> skus
    ) {
        SkuStocks stocks = SkuStocks.of(stockRepositoryPort.findAllBySkuIds(skus.stream().map(Sku::id).toList()));
        List<ProductImage> images = productImageRepositoryPort.findAllByProductId(product.id());

        ProductSaleSummary summary = ProductSaleSummary.ofSkus(product.saleStatus(), product.salePrice(), product.listPrice(), skus, stocks);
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
            .skus(toSkuInfos(product, skus, stocks, optionValueRanks(groups, valuesByGroupId)))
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

    private static List<ProductSkuInfo> toSkuInfos(Product product, List<Sku> skus, SkuStocks stocks, Map<Long, Integer> optionValueRanks) {
        return skus.stream()
            .map(sku -> new ProductSkuInfo(
                sku.id(),
                orderedOptionValueIds(sku, optionValueRanks),
                sku.additionalPrice(),
                ProductPricing.skuSalePrice(product.salePrice(), sku.additionalPrice()),
                SaleAvailability.ofSku(product.saleStatus(), sku.saleStatus(), stocks.snapshotOf(sku.id()))
            ))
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
