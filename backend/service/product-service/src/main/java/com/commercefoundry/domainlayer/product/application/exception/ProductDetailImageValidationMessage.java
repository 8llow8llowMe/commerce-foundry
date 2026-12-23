package com.commercefoundry.domainlayer.product.application.exception;

/**
 * 관리 이미지 교체 요청 검증 (#678). version 은 {@link ProductEditValidationMessage#VERSION_REQUIRED_OR_MIN}, 경로 상품 아이디는
 * {@link ProductValidationMessage#ID_POSITIVE} 를 재사용한다.
 */
public final class ProductDetailImageValidationMessage {

    public static final String APPROVALS_REQUIRED = "PRODUCT_DETAIL_IMAGE_101:승인(approvals)은 한 건 이상이고 비어 있는 원소가 없어야 합니다.";
    public static final String APPROVALS_SIZE_MAX = "PRODUCT_DETAIL_IMAGE_102:승인(approvals)은 최대 100건입니다.";
    public static final String SOURCE_SHA256_FORMAT = "PRODUCT_DETAIL_IMAGE_103:원본 해시(sourceSha256)는 64자리 소문자 16진수여야 합니다.";
    public static final String STORAGE_KEY_FORMAT = "PRODUCT_DETAIL_IMAGE_104:관리 키(storageKey) 형식이 올바르지 않습니다.";
    public static final String SOURCE_SHA256_DUPLICATED = "PRODUCT_DETAIL_IMAGE_105:원본 해시(sourceSha256)가 겹칩니다.";

    private ProductDetailImageValidationMessage() {
    }
}
