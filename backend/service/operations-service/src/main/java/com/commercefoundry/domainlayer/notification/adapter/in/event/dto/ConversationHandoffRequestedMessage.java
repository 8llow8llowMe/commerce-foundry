package com.commercefoundry.domainlayer.notification.adapter.in.event.dto;

import java.time.Instant;

/**
 * support-service {@code conversation-handoff-requested} v1 페이로드의 받는 쪽 모양 (#471-B). 토픽 {@code <ns>.support.conversation-handoff-requested}, 키는 대화 아이디.
 * 아이디는 문자열이다(JS 정밀도). 고객 메시지 · 개인정보는 오지 않는다.
 */
public record ConversationHandoffRequestedMessage(String conversationId, String handoffId, String reason, String requestedBy, Instant requestedAt) {

    /** 이벤트 종류 — 토픽 끝 토막. */
    public static final String EVENT_TYPE = "conversation-handoff-requested";
    public static final int SCHEMA_VERSION = 1;
    /** 토픽 이름의 생산 서비스 토막. */
    public static final String PRODUCER = "support";
}
