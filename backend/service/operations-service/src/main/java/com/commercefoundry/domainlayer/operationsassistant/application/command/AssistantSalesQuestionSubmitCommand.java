package com.commercefoundry.domainlayer.operationsassistant.application.command;

/**
 * 어드민 질문 접수 입력 원문. 형식 검증은 권한 · 기능 플래그 확인 뒤 Facade 가 한다 — 권한 없는 요청이 입력 형식 오류(400)보다 403 을 먼저 받게.
 *
 * @param requestKey {@code Idempotency-Key} 헤더 원문. 없으면 null
 * @param periodType {@code DAILY} · {@code WEEKLY} · {@code MONTHLY}
 * @param date 매장 시간대 {@code yyyy-MM-dd}. 없으면 null — 가장 최근에 끝난 기간
 * @param currency {@code KRW} · {@code USD}
 * @param sourceSalesReportJobId 근거로 삼을 매출 리포트 작업 아이디 (양의 십진수 문자열)
 */
public record AssistantSalesQuestionSubmitCommand(String requestKey, String periodType, String date, String currency, String sourceSalesReportJobId) {
}
