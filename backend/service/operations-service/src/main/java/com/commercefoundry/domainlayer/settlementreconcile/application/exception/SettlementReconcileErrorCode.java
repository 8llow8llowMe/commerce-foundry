package com.commercefoundry.domainlayer.settlementreconcile.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 어드민 정산 재대사 등록 오류 코드 (#219 PR3c, {@code coding-conventions.md} §8-2). payment 의 {@code SETTLEMENT_*} 와 겹치지 않게
 * 접두어를 {@code SETTLEMENT_RECONCILE_} 로 연다. 대역 — {@code 0xx} 업무 충돌(409), {@code 1xx} 요청 검증(400), {@code 5xx} 일시 장애(503).
 *
 * <p>{@code 101~102} 는 본문 필드 필수 검증이라 {@link SettlementReconcileValidationMessage} 가 들고, 여기에는 시계(오늘)가 있어야 알 수 있는
 * 기간 규칙({@code 103~105})과 역직렬화 폴백({@code 100})만 둔다. 문구는 운영자가 읽는 말이다 — 기술 용어를 싣지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum SettlementReconcileErrorCode {

    DISABLED("SETTLEMENT_RECONCILE_001", "정산 대사가 꺼져 있습니다.", HttpStatus.CONFLICT),
    /** 같은 기간의 요청이 동시에 들어와 작업 등록이 겹쳤다. 다시 누르면 먼저 만든 작업을 받는다. */
    REQUEST_CONFLICT("SETTLEMENT_RECONCILE_002", "같은 기간의 정산 대사 요청이 동시에 들어왔습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT),

    INVALID_REQUEST("SETTLEMENT_RECONCILE_100", "정산 대사 요청 값이 올바르지 않습니다. 날짜는 yyyy-MM-dd 형식으로 입력해 주세요.", HttpStatus.BAD_REQUEST),
    PERIOD_ORDER_INVALID("SETTLEMENT_RECONCILE_103", "시작일은 종료일보다 늦을 수 없습니다.", HttpStatus.BAD_REQUEST),
    TO_NOT_PAST("SETTLEMENT_RECONCILE_104", "종료일은 어제까지만 선택할 수 있습니다.", HttpStatus.BAD_REQUEST),
    FROM_TOO_OLD("SETTLEMENT_RECONCILE_105", "시작일은 오늘로부터 90일 전까지만 선택할 수 있습니다.", HttpStatus.BAD_REQUEST),

    REGISTRATION_UNAVAILABLE("SETTLEMENT_RECONCILE_501", "정산 대사 작업을 등록하지 못했습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
