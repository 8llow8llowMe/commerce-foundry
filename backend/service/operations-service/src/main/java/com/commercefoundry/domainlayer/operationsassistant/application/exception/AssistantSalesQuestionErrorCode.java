package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum AssistantSalesQuestionErrorCode {
    NOT_FOUND("OPERATIONS_ASSISTANT_001", "조회할 수 있는 순매출 질문이 없습니다.", HttpStatus.NOT_FOUND),
    REQUEST_CONFLICT("OPERATIONS_ASSISTANT_002", "같은 요청 키로 진행 중인 질문과 입력이 다릅니다. 새 요청 키로 다시 질문해 주세요.", HttpStatus.CONFLICT),
    INQUIRY_NOT_FOUND("OPERATIONS_ASSISTANT_003", "조회할 수 있는 매출 문의가 없습니다.", HttpStatus.NOT_FOUND),
    INVALID_QUESTION_ID("OPERATIONS_ASSISTANT_101", "질문 아이디는 양의 정수여야 합니다.", HttpStatus.BAD_REQUEST),
    INVALID_QUESTION_INPUT("OPERATIONS_ASSISTANT_102", "질문 입력이 올바르지 않습니다. 기간 단위 · 날짜 · 통화 · 리포트 작업 아이디를 확인해 주세요.", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST_KEY("OPERATIONS_ASSISTANT_103", "Idempotency-Key 헤더는 UUID 형식이어야 합니다.", HttpStatus.BAD_REQUEST),
    UNFINISHED_PERIOD("OPERATIONS_ASSISTANT_104", "매장 시간대에서 끝난 기간만 질문할 수 있습니다.", HttpStatus.BAD_REQUEST),
    INVALID_INQUIRY_TEXT("OPERATIONS_ASSISTANT_105", "질문은 줄바꿈 없이 1자 이상 200자 이하의 문장으로 입력해 주세요.", HttpStatus.BAD_REQUEST),
    PERSONAL_DATA_IN_INQUIRY("OPERATIONS_ASSISTANT_106",
        "전화번호 · 주소 · 계좌번호처럼 보이는 표현이 있어 질문을 접수하지 않았습니다. 그 표현을 빼거나 바꿔 다시 질문해 주세요. "
            + "‘~로’ 바로 뒤에 숫자를 쓰면 주소로 볼 수 있습니다.", HttpStatus.BAD_REQUEST),
    READ_UNAVAILABLE("OPERATIONS_ASSISTANT_501", "순매출 질문을 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    SUBMISSION_UNAVAILABLE("OPERATIONS_ASSISTANT_502", "질문 접수를 지금 사용할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    SUBMISSION_STORAGE_UNAVAILABLE("OPERATIONS_ASSISTANT_503", "질문을 지금 접수할 수 없습니다. 같은 요청 키로 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    INQUIRY_READ_UNAVAILABLE("OPERATIONS_ASSISTANT_504", "매출 문의를 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
