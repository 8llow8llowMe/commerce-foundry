package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 상품 본문의 관리 이미지 교체 오류 (#678, {@code migration-guide.md} D5). {@code PRODUCT_0xx} 가 차 있어 새 접두어를 연다.
 * 없는 상품 {@code PRODUCT_001}, 버전 충돌 {@code PRODUCT_010} 은 {@link ProductErrorCode} 를 재사용한다.
 * 메시지에 원본 주소 · 본문 · 관리 키를 싣지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum ProductDetailImageErrorCode {
    /** {@code product-detail-image-migration.enabled} 가 꺼져 있다 — GET · POST 모두. 다시 불러도 풀리지 않는다 */
    MIGRATION_DISABLED("PRODUCT_DETAIL_IMAGE_001", "상품 상세 이미지 이관이 꺼져 있습니다.", HttpStatus.CONFLICT),
    /**
     * 스토리지 장애 · 꺼짐 · 거절, 읽는 도중 객체가 바뀜, 확인 예산 초과, 공개 주소가 https 가 아님, 미디어 기준 주소 미설정. 저장하지 않았으므로 다시 불러도 된다.
     * 설정 문제는 다시 불러도 풀리지 않아 호출자가 횟수를 제한한다 — 실제 이유는 WARN 로그의 reason 이다
     */
    STORAGE_UNDETERMINED("PRODUCT_DETAIL_IMAGE_002", "관리 이미지를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 관리 키와 공개 주소가 서로 역산되지 않거나, 본문에서 주소의 원문 위치를 찾지 못했거나, 정제하면 남은 원본 이미지가 지워지거나 주소가 바뀐다 */
    REPLACEMENT_REJECTED("PRODUCT_DETAIL_IMAGE_003", "본문의 이미지 주소를 관리 이미지로 바꿀 수 없습니다. 미디어 주소 설정과 본문을 확인해 주세요.", HttpStatus.CONFLICT),
    /** 상한은 어드민 상품 수정과 같다 */
    DESCRIPTION_TOO_LONG("PRODUCT_DETAIL_IMAGE_004", "이미지 주소를 바꾼 상세설명이 200000자를 넘습니다.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
