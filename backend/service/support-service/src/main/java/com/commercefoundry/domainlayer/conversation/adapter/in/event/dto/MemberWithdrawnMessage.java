package com.commercefoundry.domainlayer.conversation.adapter.in.event.dto;

import java.time.Instant;

/**
 * 고객 탈퇴 이벤트 페이로드 — 토픽 {@code <ns>.auth.member-withdrawn}, 키는 회원 아이디(#1932). 계약 정본은 발행하는 auth-service 의 {@code MemberWithdrawnMessage} 다.
 *
 * @param memberId    회원 아이디(Snowflake, 문자열) — 봉투 aggregateId · Kafka 키와 같아야 한다
 * @param withdrawnAt 탈퇴 시각 — 계약 확인에만 쓴다. 상담의 종료 시각은 처리한 시각이다
 */
public record MemberWithdrawnMessage(String memberId, Instant withdrawnAt) {

    public static final String EVENT_TYPE = "member-withdrawn";
    public static final int SCHEMA_VERSION = 1;
    /** 봉투 aggregateType. */
    public static final String AGGREGATE_TYPE = "member";
    /** 이 이벤트를 내는 서비스 — 토픽 이름의 생산 서비스 토막이자 봉투 producer. */
    public static final String PRODUCER_SERVICE = "auth";
}
