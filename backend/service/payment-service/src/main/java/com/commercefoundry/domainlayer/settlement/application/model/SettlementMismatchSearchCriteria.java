package com.commercefoundry.domainlayer.settlement.application.model;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import java.time.LocalDate;

/**
 * 어드민 불일치 목록 조회 조건 — 검증을 마친 값이다. null 인 조건은 걸지 않고, 날짜는 둘 다 있거나 둘 다 없다.
 *
 * @param from 처음 발견한 매출일의 시작 (포함)
 * @param to 처음 발견한 매출일의 끝 (포함)
 */
public record SettlementMismatchSearchCriteria(
    SettlementMismatchStatus status, SettlementMismatchType type, LocalDate from, LocalDate to, int page, int size
) {
}
