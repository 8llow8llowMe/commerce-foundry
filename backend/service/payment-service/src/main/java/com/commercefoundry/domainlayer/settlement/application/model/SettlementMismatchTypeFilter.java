package com.commercefoundry.domainlayer.settlement.application.model;

/**
 * 어드민 불일치 목록의 종류 입력 — 컨트롤러가 domain 을 쓰지 않으려고 둔 요청 파라미터 타입이다. 이름은 {@code SettlementMismatchType} 과 같아야 한다
 * (Processor 가 이름으로 옮긴다).
 */
public enum SettlementMismatchTypeFilter {
    AMOUNT, STATUS, MISSING_IN_PG, MISSING_IN_LEDGER, CANCEL_TOTAL
}
