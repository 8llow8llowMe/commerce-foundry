package com.commercefoundry.domainlayer.conversation.application.info;

/**
 * 신규 저장만 FAQ를 시도하며, 확정 단계는 저장 직후의 대화 버전을 확인한다.
 *
 * @param sensitiveContent 새로 저장한 고객 메시지의 마스킹 전 원문에 민감 정보(주민번호 · 카드 · 계좌 · 비밀번호/인증번호 등)가 있었는지(#471).
 *                         분류만 싣고 원문은 싣지 않는다. 저장 본문은 마스킹돼 다시 판정할 수 없으므로 이관 · FAQ · 공개 근거 판정이 이 값을 함께 본다.
 *                         같은 키 재생({@code inserted=false})과 상담원 메시지는 항상 false 다 — 재생 판정은 마스킹된 본문을 비교하므로 원문이 처음과 다를 수 있고,
 *                         재생은 이관 · 자동 답변을 다시 열지 않는다
 */
public record MessageAppendInfo(MessageInfo message, boolean inserted, Long conversationVersion, boolean sensitiveContent) {
}
