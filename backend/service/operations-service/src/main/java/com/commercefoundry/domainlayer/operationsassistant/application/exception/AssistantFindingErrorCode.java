package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 어드민 운영 비서 탐지 결과 조회 (#224 P3-1) · 설명 (#224) 오류. 질문({@code OPERATIONS_ASSISTANT_})과 다른 기능이라 접두어 {@code ASSISTANT_FINDING_} 을 연다.
 * 목록의 필드별 검증 코드는 {@link AssistantFindingValidationMessage} 가 갖는다({@code 101~103}). 설명은 권한을 먼저 보려고 Facade 가 검증하므로 여기 둔다.
 */
@Getter
@RequiredArgsConstructor
public enum AssistantFindingErrorCode {

    /** 설명을 요청할 수 없는 종류 — 모르는 종류 · 권한 밖 · 꺼진 종류를 구분하지 않는다. */
    EXPLANATION_TYPE_NOT_FOUND("ASSISTANT_FINDING_001", "설명을 요청할 수 있는 탐지 종류가 아닙니다.", HttpStatus.NOT_FOUND),
    /** 본인이 요청한 설명이 아니거나, 지금은 볼 수 없는 종류의 설명이다. */
    EXPLANATION_NOT_FOUND("ASSISTANT_FINDING_002", "조회할 수 있는 탐지 결과 설명이 없습니다.", HttpStatus.NOT_FOUND),
    EXPLANATION_REQUEST_CONFLICT("ASSISTANT_FINDING_003", "같은 요청 키로 진행 중인 설명과 탐지 종류가 다릅니다. 새 요청 키로 다시 요청해 주세요.", HttpStatus.CONFLICT),
    /** 접두어 없는 검증 메시지의 폴백, 없는 상태 값({@code status=DONE}). */
    INVALID_REQUEST("ASSISTANT_FINDING_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /**
     * page × size 가 int 를 넘는 페이지({@code page=21474837&size=100}). 저장소가 오프셋을 만들다 실패하기 전에 DB 를 읽지 않고 거절한다.
     * 코드 · 문구는 page 하한 검증({@link AssistantFindingValidationMessage#PAGE_RANGE})과 같다.
     */
    PAGE_OUT_OF_RANGE("ASSISTANT_FINDING_101", "page 는 0 이상이고 page × size 는 2147483647 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    /** 설명 접수의 종류 형식. 코드 · 문구는 목록의 종류 검증({@link AssistantFindingValidationMessage#TYPE_PATTERN})과 같다. */
    INVALID_EXPLANATION_TYPE("ASSISTANT_FINDING_103", "type 은 영문 대문자로 시작하는 영문 대문자 · 숫자 · 밑줄 1 ~ 48자여야 합니다.", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST_KEY("ASSISTANT_FINDING_104", "Idempotency-Key 헤더는 UUID 형식이어야 합니다.", HttpStatus.BAD_REQUEST),
    INVALID_EXPLANATION_ID("ASSISTANT_FINDING_105", "설명 아이디는 양의 정수여야 합니다.", HttpStatus.BAD_REQUEST),
    READ_UNAVAILABLE("ASSISTANT_FINDING_501", "탐지 결과를 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 플래그 꺼짐 · 이 인스턴스에 모델 없음 · 작업 엔진 거절. */
    EXPLANATION_UNAVAILABLE("ASSISTANT_FINDING_502", "탐지 결과 설명을 지금 사용할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    EXPLANATION_STORAGE_UNAVAILABLE("ASSISTANT_FINDING_503", "탐지 결과 설명을 지금 접수할 수 없습니다. 같은 요청 키로 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    EXPLANATION_READ_UNAVAILABLE("ASSISTANT_FINDING_504", "탐지 결과 설명을 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 숫자가 아닌 page · size. */
    PARAMETER_TYPE_INVALID("ASSISTANT_FINDING_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
