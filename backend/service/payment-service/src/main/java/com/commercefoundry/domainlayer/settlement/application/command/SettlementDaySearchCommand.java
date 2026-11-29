package com.commercefoundry.domainlayer.settlement.application.command;

import java.time.LocalDate;

/**
 * 어드민 매출일 요약 조회 입력.
 *
 * @param from 조회 시작 매출일 (KST, 포함)
 * @param to 조회 종료 매출일 (KST, 포함)
 */
public record SettlementDaySearchCommand(LocalDate from, LocalDate to) {
}
