package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 추가 통화 가격 어드민 편집 오류 (#20 B2, {@code usd-pricing-guide.md} §7-2). {@code PRODUCT_0xx} · {@code PRODUCT_1xx} 가 차 있어 새 접두어를 연다.
 * 없는 상품 {@code PRODUCT_001}, 버전 충돌 {@code PRODUCT_010}, 깨진 본문 · 지원하지 않는 통화 키 {@code PRODUCT_100} 은 {@link ProductErrorCode} 를 재사용한다.
 * 메시지에 통화 · 금액 · SKU 아이디를 싣지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum ProductPriceErrorCode {
    /** {@code additional-currency-pricing.admin-edit-enabled} 가 꺼져 있다 — GET · PATCH 모두. FE 는 이 코드로 섹션을 숨긴다 */
    ADMIN_EDIT_DISABLED("PRODUCT_PRICE_001", "추가 통화 가격 편집이 꺼져 있습니다.", HttpStatus.CONFLICT),
    /** 기준통화 금액은 기존 가격 · SKU 편집(PUT /pricing · PUT /skus)이 바꾼다 */
    BASE_CURRENCY_NOT_EDITABLE("PRODUCT_PRICE_002", "기준통화 가격은 이 화면에서 바꾸거나 지울 수 없습니다.", HttpStatus.BAD_REQUEST),
    /** 다른 상품의 SKU · 없는 SKU */
    SKU_NOT_IN_PRODUCT("PRODUCT_PRICE_003", "이 상품의 SKU 가 아닌 아이디가 있습니다.", HttpStatus.BAD_REQUEST),
    /** 편집한 통화의 지원 SKU 가 0개가 된다. 통화를 끄려면 통화 값을 null 로 보낸다 */
    NO_SUPPORTED_SKU("PRODUCT_PRICE_004", "통화마다 판매할 SKU 가 하나 이상 있어야 합니다. 통화를 끄려면 통화 값을 null 로 보내 주세요.", HttpStatus.BAD_REQUEST),
    /** 정가 ≤ 판매가, 판매중 지원 SKU 에 추가금 0 없음, 합산 범위 초과 */
    PRICE_RULE_VIOLATED("PRODUCT_PRICE_005", "통화별 가격 규칙을 만족하지 않습니다. 정가는 판매가보다 높고, 판매중 SKU 하나는 추가금이 0 이어야 합니다.",
        HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
