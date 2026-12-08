package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum AssistantSalesQuestionErrorCode {
    NOT_FOUND("OPERATIONS_ASSISTANT_001", "조회할 수 있는 순매출 질문이 없습니다.", HttpStatus.NOT_FOUND),
    INVALID_QUESTION_ID("OPERATIONS_ASSISTANT_101", "질문 아이디는 양의 정수여야 합니다.", HttpStatus.BAD_REQUEST),
    READ_UNAVAILABLE("OPERATIONS_ASSISTANT_501", "순매출 질문을 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
