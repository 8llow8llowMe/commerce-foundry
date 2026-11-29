package com.commercefoundry.domainlayer.settlementreconcile.application.command;

import java.time.LocalDate;

/**
 * 어드민 정산 재대사 등록 입력. 날짜는 요청 본문 검증({@code @NotNull})을 지난 값이라 null 이 아니다 — 기간 규칙은 Processor 가 오늘(KST) 기준으로 본다.
 *
 * @param memberId 요청한 관리자 (access 토큰의 memberId)
 * @param from 시작 PG 매출일 (포함)
 * @param to 종료 PG 매출일 (포함)
 */
public record SettlementReconcileRegisterCommand(long memberId, LocalDate from, LocalDate to) {
}
