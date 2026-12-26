package com.commercefoundry.domainlayer.member.adapter.out.event;

import java.time.Instant;

/**
 * {@code member-withdrawn} v1 페이로드 — 토픽 {@code <ns>.auth.member-withdrawn}, 키는 회원 아이디 (#884). 필드를 바꾸면 스키마 버전을 올린다.
 *
 * <p>아이디와 시각만 싣는다. 탈퇴 전 이메일 · 이름 · 전화는 싣지 않는다 — 토픽에 7일 남아 익명화를 되돌린다.
 *
 * @param memberId    회원 아이디 (Snowflake, 문자열) — 봉투 aggregateId · Kafka 키와 같다. 탈퇴는 한 번뿐이라 받는 쪽 멱등 키로도 쓸 수 있다
 * @param withdrawnAt 탈퇴 시각 (ISO-8601 UTC) — {@code auth.member.withdrawn_at} 과 같은 값
 */
public record MemberWithdrawnMessage(String memberId, Instant withdrawnAt) {

    /** 이벤트 종류 — 토픽 끝 토막. */
    public static final String EVENT_TYPE = "member-withdrawn";
    public static final int SCHEMA_VERSION = 1;
    /** 봉투 aggregateType. */
    public static final String AGGREGATE_TYPE = "member";
}
