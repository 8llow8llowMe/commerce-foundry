package com.commercefoundry.domainlayer.product.adapter.in.event.dto;

/**
 * 고객 탈퇴 이벤트의 페이로드 중 product-service 가 읽는 부분 — 토픽 {@code <ns>.auth.member-withdrawn}, 키는 회원 아이디 (#1927).
 * 계약 정본은 발행하는 auth-service 의 {@code MemberWithdrawnMessage} 다. 탈퇴 시각({@code withdrawnAt})은 쓰지 않아 읽지 않고, 모르는 필드는 무시한다.
 *
 * @param memberId 회원 아이디 (Snowflake, 문자열) — 봉투 aggregateId · Kafka 키와 같아야 한다
 */
public record MemberWithdrawnMessage(String memberId) {

    public static final String EVENT_TYPE = "member-withdrawn";
    public static final int SCHEMA_VERSION = 1;
    /** 봉투 aggregateType. */
    public static final String AGGREGATE_TYPE = "member";
    /** 이 이벤트를 내는 서비스 — 토픽 이름의 생산 서비스 토막이자 봉투 producer. */
    public static final String PRODUCER_SERVICE = "auth";
}
