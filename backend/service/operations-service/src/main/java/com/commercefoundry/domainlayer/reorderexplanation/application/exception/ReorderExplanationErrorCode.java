package com.commercefoundry.domainlayer.reorderexplanation.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ReorderExplanationErrorCode {
    SNAPSHOT_NOT_FOUND("REORDER_EXPLANATION_001", "재주문 추천을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SNAPSHOT_STALE("REORDER_EXPLANATION_021", "재주문 추천이 갱신되었습니다. 최신 화면에서 다시 요청해 주세요.", HttpStatus.CONFLICT),
    INPUT_CONFLICT("REORDER_EXPLANATION_022", "이미 고정된 재주문 설명 입력입니다.", HttpStatus.CONFLICT),
    INVALID_REQUEST("REORDER_EXPLANATION_100", "재주문 설명 요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    UNAVAILABLE("REORDER_EXPLANATION_501", "재주문 설명 작업을 등록할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
