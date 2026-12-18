package com.commercefoundry.domainlayer.product.adapter.in.web.presenter;

import com.commercefoundry.commerce.support.web.MoneyItems;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CategoryPathItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductContentBlockFitItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductContentBlockItem;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlockInfo;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CustomOrderFieldItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CustomOrderItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.PreorderItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductImageItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductOptionGroupItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductOptionValueItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductSkuItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductThumbnailItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.application.info.CategoryPathInfo;
import com.commercefoundry.domainlayer.product.application.info.CustomOrderFieldInfo;
import com.commercefoundry.domainlayer.product.application.info.CustomOrderInfo;
import com.commercefoundry.domainlayer.product.application.info.PreorderInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductImageInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductListItemInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionGroupInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionValueInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductSkuInfo;
import com.commercefoundry.persistence.dto.SliceResponse;
import java.util.Locale;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Component;

/**
 * 고객 상품 응답. 식별자 {@code long → String}, 금액 {@code Money → MoneyItem}, 판매 상태 → metadata, 미디어 유형 → 화면 종류(IMAGE · VIDEO) 변환만 한다.
 */
@Component
public class ProductWebPresenter {

    private static final String MEDIA_TYPE_IMAGE = "IMAGE";
    private static final String MEDIA_TYPE_VIDEO = "VIDEO";

    public SliceResponse<ProductListItemResponse> toListResponse(Slice<ProductListItemInfo> slice) {
        return toListResponse(slice, Locale.KOREAN);
    }

    public SliceResponse<ProductListItemResponse> toListResponse(Slice<ProductListItemInfo> slice, Locale locale) {
        return SliceResponse.of(slice).map(info -> toListItem(info, locale));
    }

    public ProductDetailResponse toDetailResponse(ProductDetailInfo info) {
        return toDetailResponse(info, Locale.KOREAN);
    }

    public ProductDetailResponse toDetailResponse(ProductDetailInfo info, Locale locale) {
        return ProductDetailResponse.builder()
            .productId(String.valueOf(info.productId()))
            .name(info.name())
            .summary(info.summary())
            .categoryPath(info.categoryPath().stream().map(this::toCategoryPathItem).toList())
            .thumbnail(toThumbnailItem(info.thumbnail()))
            .images(info.images().stream().map(this::toImageItem).toList())
            .descriptionHtml(info.descriptionHtml())
            .salePrice(MoneyItems.of(info.salePrice()))
            .listPrice(MoneyItems.of(info.listPrice()))
            .discountRate(info.discountRate())
            .saleStatus(info.saleStatus().toMetadata(locale))
            .maxQuantityPerOrder(info.maxQuantityPerOrder())
            .optionGroups(info.optionGroups().stream().map(this::toOptionGroupItem).toList())
            .skus(info.skus().stream().map(sku -> toSkuItem(sku, locale)).toList())
            .customOrder(toCustomOrderItem(info.customOrder()))
            .preorder(toPreorderItem(info.preorder()))
            .contentBlocks(info.contentBlocks().stream().map(block -> toContentBlockItem(block, locale)).toList())
            .build();
    }

    /** 문구는 Processor 가 언어를 이미 골랐다. 유형 metadata 만 여기서 표시 언어로 바꾼다. 블록 이미지는 갤러리 이미지라 mediaType 이 IMAGE 다. */
    private ProductContentBlockItem toContentBlockItem(ProductContentBlockInfo block, Locale locale) {
        ProductContentBlockInfo.Fit fit = block.fit();
        return ProductContentBlockItem.builder()
            .type(block.type().toMetadata(locale))
            .title(block.title())
            .bodyHtml(block.bodyHtml())
            .images(block.images().stream().map(this::toImageItem).toList())
            .fit(fit == null ? null : ProductContentBlockFitItem.builder()
                .modelHeightCm(fit.modelHeightCm())
                .wornSize(fit.wornSize())
                .note(fit.note())
                .build())
            .build();
    }

    private ProductListItemResponse toListItem(ProductListItemInfo info, Locale locale) {
        return ProductListItemResponse.builder()
            .productId(String.valueOf(info.productId()))
            .name(info.name())
            .thumbnail(toThumbnailItem(info.thumbnail()))
            .hoverImage(toThumbnailItem(info.hoverImage()))
            .salePrice(MoneyItems.of(info.salePrice()))
            .listPrice(MoneyItems.of(info.listPrice()))
            .discountRate(info.discountRate())
            .hasOptionSurcharge(info.hasOptionSurcharge())
            .saleStatus(info.saleStatus().toMetadata(locale))
            .customOrder(info.customOrder())
            .preorder(info.preorder())
            .build();
    }

    private ProductThumbnailItem toThumbnailItem(ProductImageInfo image) {
        if (image == null) {
            return null;
        }
        return ProductThumbnailItem.builder()
            .imageId(String.valueOf(image.imageId()))
            .url(image.url())
            .width(image.width())
            .height(image.height())
            .altText(image.altText())
            .build();
    }

    /** 영상만 VIDEO 이고 갤러리 이미지는 IMAGE 다. 포스터는 영상일 때만 값이 있다(도메인 · DB check 가 보장). */
    private ProductImageItem toImageItem(ProductImageInfo image) {
        return ProductImageItem.builder()
            .imageId(String.valueOf(image.imageId()))
            .mediaType(image.imageType().isVideo() ? MEDIA_TYPE_VIDEO : MEDIA_TYPE_IMAGE)
            .url(image.url())
            .posterUrl(image.posterUrl())
            .width(image.width())
            .height(image.height())
            .altText(image.altText())
            .displayOrder(image.displayOrder())
            .build();
    }

    private CategoryPathItem toCategoryPathItem(CategoryPathInfo category) {
        return CategoryPathItem.builder()
            .categoryId(String.valueOf(category.categoryId()))
            .name(category.name())
            .build();
    }

    private ProductOptionGroupItem toOptionGroupItem(ProductOptionGroupInfo group) {
        return ProductOptionGroupItem.builder()
            .optionGroupId(String.valueOf(group.optionGroupId()))
            .name(group.name())
            .displayOrder(group.displayOrder())
            .values(group.values().stream().map(this::toOptionValueItem).toList())
            .build();
    }

    private ProductOptionValueItem toOptionValueItem(ProductOptionValueInfo value) {
        return ProductOptionValueItem.builder()
            .optionValueId(String.valueOf(value.optionValueId()))
            .name(value.name())
            .displayOrder(value.displayOrder())
            .build();
    }

    private ProductSkuItem toSkuItem(ProductSkuInfo sku, Locale locale) {
        return ProductSkuItem.builder()
            .skuId(String.valueOf(sku.skuId()))
            .optionValueIds(sku.optionValueIds().stream().map(String::valueOf).toList())
            .additionalPrice(MoneyItems.of(sku.additionalPrice()))
            .salePrice(MoneyItems.of(sku.salePrice()))
            .saleStatus(sku.saleStatus().toMetadata(locale))
            .soldInCurrency(sku.soldInCurrency())
            .build();
    }

    private CustomOrderItem toCustomOrderItem(CustomOrderInfo customOrder) {
        if (customOrder == null) {
            return null;
        }
        return CustomOrderItem.builder()
            .notice(customOrder.notice())
            .leadTimeDays(customOrder.leadTimeDays())
            .fields(customOrder.fields().stream().map(this::toCustomOrderFieldItem).toList())
            .build();
    }

    private PreorderItem toPreorderItem(PreorderInfo preorder) {
        if (preorder == null) {
            return null;
        }
        return PreorderItem.builder()
            .expectedShipDate(preorder.expectedShipDate())
            .build();
    }

    private CustomOrderFieldItem toCustomOrderFieldItem(CustomOrderFieldInfo field) {
        return CustomOrderFieldItem.builder()
            .fieldKey(field.fieldKey())
            .label(field.label())
            .inputType(field.inputType().name())
            .unit(field.unit())
            .required(field.required())
            .min(field.min())
            .max(field.max())
            .step(field.step())
            .helpText(field.helpText())
            .build();
    }
}
