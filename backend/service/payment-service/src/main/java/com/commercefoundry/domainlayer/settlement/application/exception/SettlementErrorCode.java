package com.commercefoundry.domainlayer.settlement.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 정산 수집 · 대사 오류 코드 (#219). payment-service 의 {@code PAYMENT_1xx} 와 섞지 않으려고 컨텍스트 접두어를 따로 연다 ({@code coding-conventions.md} §8-2).
 * 폴백(깨진 JSON · 형식 오류)은 서비스 공용 {@code PAYMENT_100} 이다. 번호는 #219 설계에서 정해 두었다 — {@code SETTLEMENT_001}(기능 꺼짐) ·
 * {@code SETTLEMENT_003}(PG 수집 실패) · {@code SETTLEMENT_1xx}(요청 검증)는 그 코드를 쓰는 진입 · PG 연동이 들어올 때 더한다.
 */
@Getter
@RequiredArgsConstructor
public enum SettlementErrorCode {

    RECONCILE_CONFLICT("SETTLEMENT_002", "같은 매출일의 정산 수집 · 대사가 겹쳤습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
