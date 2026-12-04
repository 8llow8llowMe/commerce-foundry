package com.commercefoundry.domainlayer.conversation.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ConversationMetricsErrorCode {
    INVALID_WINDOW("SUPPORT_123", "조회 시각은 0001년부터 9999년 범위여야 하며, 조회 기간은 양수이고 최대 31일입니다.", HttpStatus.BAD_REQUEST),
    INVALID_DATE_WINDOW("SUPPORT_124", "조회 날짜는 0001년부터 9999년 범위여야 하며, 조회 기간은 1일부터 31일까지입니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("SUPPORT_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("SUPPORT_199", "필수 요청 파라미터가 누락되었습니다.", HttpStatus.BAD_REQUEST),
    UNAVAILABLE("SUPPORT_504", "상담 지표를 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
