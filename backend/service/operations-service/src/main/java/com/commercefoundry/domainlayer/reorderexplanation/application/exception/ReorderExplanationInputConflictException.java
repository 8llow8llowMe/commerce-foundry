package com.commercefoundry.domainlayer.reorderexplanation.application.exception;

/** 동일 세대·레시피 입력을 다른 요청자가 이미 고정했다. 소유자나 입력값은 드러내지 않는다. */
public final class ReorderExplanationInputConflictException extends RuntimeException {

    public ReorderExplanationInputConflictException() {
        super("이미 고정된 재주문 설명 입력입니다.");
    }
}
