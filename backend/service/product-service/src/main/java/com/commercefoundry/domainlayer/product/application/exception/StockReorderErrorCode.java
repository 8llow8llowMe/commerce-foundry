package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum StockReorderErrorCode {

    NOT_FOUND_SKU("STOCK_REORDER_001", "존재하지 않거나 삭제된 상품의 SKU입니다.", HttpStatus.NOT_FOUND),
    SETTING_BUSY("STOCK_REORDER_002", "다른 SKU 변경을 처리 중입니다. 다시 시도해 주세요.", HttpStatus.CONFLICT),
    EMPTY_SETTING("STOCK_REORDER_003", "납기 또는 입고 예정 수량 중 하나는 입력해 주세요. 둘 다 지우려면 설정 삭제를 사용하세요.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
