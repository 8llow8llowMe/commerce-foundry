package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 어드민 운영 비서 탐지 결과 조회 오류 (#224 P3-1). 질문({@code OPERATIONS_ASSISTANT_})과 다른 기능이라 접두어 {@code ASSISTANT_FINDING_} 을 연다.
 * 필드별 검증 코드는 {@link AssistantFindingValidationMessage} 가 갖는다({@code 101~103}).
 */
@Getter
@RequiredArgsConstructor
public enum AssistantFindingErrorCode {

    /** 접두어 없는 검증 메시지의 폴백, 없는 상태 값({@code status=DONE}). */
    INVALID_REQUEST("ASSISTANT_FINDING_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /**
     * page × size 가 int 를 넘는 페이지({@code page=21474837&size=100}). 저장소가 오프셋을 만들다 실패하기 전에 DB 를 읽지 않고 거절한다.
     * 코드 · 문구는 page 하한 검증({@link AssistantFindingValidationMessage#PAGE_RANGE})과 같다.
     */
    PAGE_OUT_OF_RANGE("ASSISTANT_FINDING_101", "page 는 0 이상이고 page × size 는 2147483647 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    READ_UNAVAILABLE("ASSISTANT_FINDING_501", "탐지 결과를 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 숫자가 아닌 page · size. */
    PARAMETER_TYPE_INVALID("ASSISTANT_FINDING_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
