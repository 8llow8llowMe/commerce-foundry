package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum StockReorderErrorCode {

    NOT_FOUND_SKU("STOCK_REORDER_001", "존재하지 않거나 삭제된 상품의 SKU입니다.", HttpStatus.NOT_FOUND),
    SETTING_BUSY("STOCK_REORDER_002", "다른 SKU 변경을 처리 중입니다. 다시 시도해 주세요.", HttpStatus.CONFLICT),
    EMPTY_SETTING("STOCK_REORDER_003", "납기 또는 입고 예정 수량 중 하나는 입력해 주세요. 둘 다 지우려면 설정 삭제를 사용하세요.", HttpStatus.BAD_REQUEST),
    EXPLANATION_INPUT_NOT_FOUND("STOCK_REORDER_004", "이 SKU의 재주문 추천 설명 입력을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SNAPSHOT_CHANGED("STOCK_REORDER_005", "재주문 추천이 갱신되었습니다. 최신 추천을 다시 조회해 주세요.", HttpStatus.CONFLICT),
    EXPLANATION_CONFLICT("STOCK_REORDER_006", "이 추천 세대의 설명을 요청할 수 없습니다. 최신 추천을 확인해 주세요.", HttpStatus.CONFLICT),
    EXPLANATION_UNAVAILABLE("STOCK_REORDER_007", "재주문 설명 작업을 지금 등록할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
