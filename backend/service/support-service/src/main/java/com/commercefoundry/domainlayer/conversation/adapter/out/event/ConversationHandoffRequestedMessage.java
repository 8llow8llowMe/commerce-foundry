package com.commercefoundry.domainlayer.conversation.adapter.out.event;

import java.time.Instant;

/**
 * {@code conversation-handoff-requested} v1 페이로드 — 토픽 {@code <ns>.support.conversation-handoff-requested}, 키는 대화 아이디 (#471-B). 필드를 바꾸면 스키마 버전을 올린다.
 *
 * <p>아이디 · 사유 코드 · 주체 코드 · 시각만 싣는다 — 고객 메시지 · 회원 아이디 · 비회원 세션 · 개인정보는 싣지 않는다(messaging-core 코덱의 금지 필드가 이름으로도 막는다).
 * 봉투에는 진위 확인 수단이 없어 받는 쪽은 이 값을 알림으로만 쓴다.
 *
 * @param conversationId 대화 아이디 (Snowflake, 문자열) — 봉투 aggregateId · Kafka 키와 같다. 어드민 상담 상세로 가는 링크에 쓴다
 * @param handoffId      이번 이관의 전이 기록 아이디 (문자열). 같은 대화의 이관 회차마다 다르다 — 받는 쪽 멱등 키는 {@code (conversationId, handoffId)} 다
 * @param reason         이관 진입 경로 코드 ({@code CUSTOMER_REQUEST} · {@code AI_DECISION} · {@code AI_FAILURE})
 * @param requestedBy    요청 주체 코드 ({@code CUSTOMER} · {@code GUEST} · {@code SYSTEM})
 * @param requestedAt    이관 요청 시각 (ISO-8601 UTC)
 */
public record ConversationHandoffRequestedMessage(String conversationId, String handoffId, String reason, String requestedBy, Instant requestedAt) {

    /** 이벤트 종류 — 토픽 끝 토막. */
    public static final String EVENT_TYPE = "conversation-handoff-requested";
    public static final int SCHEMA_VERSION = 1;
    /** 봉투 aggregateType. */
    public static final String AGGREGATE_TYPE = "conversation";
}
