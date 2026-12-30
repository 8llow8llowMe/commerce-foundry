package com.commercefoundry.domainlayer.operationsassistant.application.command;

/**
 * 어드민 탐지 결과 설명 접수 입력 원문. 검증은 권한 · 기능 플래그 확인 뒤 Facade 가 한다 — 권한 없는 요청이 형식 오류(400)보다 403 을 먼저 받게.
 *
 * @param requestKey {@code Idempotency-Key} 헤더 원문. 없으면 null
 * @param type 탐지 종류 코드 원문. 없으면 null
 */
public record AssistantFindingExplanationSubmitCommand(String requestKey, String type) {
}
