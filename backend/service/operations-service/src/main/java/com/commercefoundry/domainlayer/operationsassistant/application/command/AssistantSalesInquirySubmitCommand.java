package com.commercefoundry.domainlayer.operationsassistant.application.command;

/**
 * 어드민 매출 문장 문의 접수 입력 원문. 검증은 권한 · 기능 플래그 확인 뒤 Facade 가 한다 — 권한 없는 요청이 형식 오류(400)보다 403 을 먼저 받게.
 *
 * @param requestKey {@code Idempotency-Key} 헤더 원문. 없으면 null
 * @param question 질문 문장 원문. 없으면 null
 */
public record AssistantSalesInquirySubmitCommand(String requestKey, String question) {

    /** 질문 문장을 로그에 남기지 않는다. */
    @Override
    public String toString() {
        return "AssistantSalesInquirySubmitCommand[requestKey=" + requestKey + "]";
    }
}
