package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 어드민 질문 접수 결과. 다른 컨텍스트(매출 리포트)의 기간 타입을 싣지 않고 값으로 옮긴다.
 *
 * @param questionId 접수했거나 같은 요청 키로 이미 진행 중인 질문 작업 아이디
 * @param replayed 같은 요청자 · 같은 키 · 같은 입력의 진행 중 질문을 돌려줬으면 true
 * @param periodType 기간 단위 이름 ({@code DAILY} · {@code WEEKLY} · {@code MONTHLY})
 * @param startDate 준비할 때 매장 시간대로 확정한 시작일 (포함)
 * @param endDate 종료일 (포함)
 * @param zone 매장 시간대
 * @param currency 질문 통화
 */
public record AssistantSalesQuestionSubmissionInfo(long questionId, boolean replayed, String periodType, LocalDate startDate, LocalDate endDate, ZoneId zone,
    CurrencyCode currency) {
}
