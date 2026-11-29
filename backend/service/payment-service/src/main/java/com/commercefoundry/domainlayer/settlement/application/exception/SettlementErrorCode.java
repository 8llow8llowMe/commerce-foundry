package com.commercefoundry.domainlayer.settlement.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 정산 수집 · 대사 오류 코드 (#219). payment-service 의 {@code PAYMENT_1xx} 와 섞지 않으려고 컨텍스트 접두어를 따로 연다 ({@code coding-conventions.md} §8-2).
 * 폴백(깨진 JSON · 형식 오류)은 서비스 공용 {@code PAYMENT_100} 이다. 요청 DTO 검증 코드({@code SETTLEMENT_101})는 {@link SettlementValidationMessage} 에 있다.
 */
@Getter
@RequiredArgsConstructor
public enum SettlementErrorCode {

    SETTLEMENT_DISABLED("SETTLEMENT_001", "정산 수집 · 대사 기능이 꺼져 있습니다.", HttpStatus.CONFLICT),
    RECONCILE_CONFLICT("SETTLEMENT_002", "같은 매출일의 정산 수집 · 대사가 겹쳤습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT),
    PG_COLLECTION_FAILED("SETTLEMENT_003", "PG 정산 내역을 가져오지 못했습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    RECONCILE_TIMEOUT("SETTLEMENT_004", "정산 저장 · 대사가 제한 시간 안에 끝나지 않았습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    // 어드민 불일치 직접 해소 (#219 PR3b) — 어드민 화면에 그대로 보이는 문구라 운영자 언어로 쓴다
    MISMATCH_NOT_FOUND("SETTLEMENT_005", "정산 불일치를 찾을 수 없습니다. 목록을 새로고침해 주세요.", HttpStatus.NOT_FOUND),
    MISMATCH_ALREADY_RESOLVED("SETTLEMENT_006", "이미 해결된 정산 불일치입니다. 목록을 새로고침해 주세요.", HttpStatus.CONFLICT),
    MISMATCH_RESOLVE_CONFLICT("SETTLEMENT_007", "다른 곳에서 먼저 바뀐 정산 불일치입니다. 목록을 새로고침한 뒤 다시 확인해 주세요.", HttpStatus.CONFLICT),
    SOLD_DATE_OUT_OF_RANGE("SETTLEMENT_102", "대사할 수 있는 매출일은 어제부터 90일 전까지입니다.", HttpStatus.BAD_REQUEST),
    QUERY_PERIOD_INVALID("SETTLEMENT_111", "조회 시작일은 종료일보다 늦을 수 없고, 조회 기간은 92일 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    QUERY_PERIOD_NOT_PAST("SETTLEMENT_112", "정산은 어제까지의 매출일만 조회할 수 있습니다.", HttpStatus.BAD_REQUEST),
    QUERY_PERIOD_PAIR_REQUIRED("SETTLEMENT_113", "조회 시작일과 종료일은 함께 입력해 주세요.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
