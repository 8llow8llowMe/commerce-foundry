package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum RestockAlertErrorCode {

    NOT_FOUND_PRODUCT("RESTOCK_ALERT_001", "존재하지 않는 상품입니다.", HttpStatus.NOT_FOUND),
    NOT_FOUND_SKU("RESTOCK_ALERT_002", "이 상품에 없는 옵션입니다.", HttpStatus.NOT_FOUND),
    SALE_ENDED("RESTOCK_ALERT_003", "판매가 끝난 상품은 재입고 알림을 신청할 수 없습니다.", HttpStatus.CONFLICT),
    IN_STOCK("RESTOCK_ALERT_004", "지금 구매할 수 있는 상품입니다. 품절된 옵션만 재입고 알림을 신청할 수 있습니다.", HttpStatus.CONFLICT),
    LIMIT_EXCEEDED("RESTOCK_ALERT_005", "재입고 알림은 최대 100개까지 신청할 수 있습니다. 필요 없는 신청을 취소한 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
