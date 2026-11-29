package com.commercefoundry.domainlayer.settlement.application.command;

import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchStatusFilter;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchTypeFilter;
import java.time.LocalDate;

/**
 * 어드민 불일치 목록 조회 입력. 모든 필터는 선택이다. 기간(from · to)은 둘 다 있거나 둘 다 없어야 한다 — 짝 검증은 Processor 가 한다.
 *
 * @param status 처리 상태. null 이면 전체
 * @param type 불일치 종류. null 이면 전체
 * @param from 처음 발견한 매출일의 시작 (KST, 포함)
 * @param to 처음 발견한 매출일의 끝 (KST, 포함)
 * @param page 0 부터 센다
 * @param size 1~100
 */
public record SettlementMismatchSearchCommand(
    SettlementMismatchStatusFilter status, SettlementMismatchTypeFilter type, LocalDate from, LocalDate to, int page, int size
) {
}
