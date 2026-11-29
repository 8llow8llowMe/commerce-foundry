package com.commercefoundry.domainlayer.member.adapter.out.event;

import java.time.Instant;

/**
 * {@code marketing-consent-changed} v1 페이로드 — 토픽 {@code <ns>.auth.marketing-consent-changed}, 키는 회원 아이디 (#230 C3a). 필드를 바꾸면 스키마 버전을 올린다.
 *
 * <p>아이디 · 코드 · 시각만 싣는다 — 이메일 · 이름 · 전화 같은 연락처와 개인정보는 싣지 않는다(messaging-core 코덱의 금지 필드가 이름으로도 막는다).
 * 받는 쪽은 발송 직전에 auth internal API 로 연락처를 읽는다.
 *
 * @param memberId     회원 아이디 (Snowflake, 문자열) — 봉투 aggregateId · Kafka 키와 같다
 * @param agreementId  동의 이력 행 아이디 (문자열). 처리 한 건마다 다르다 — 받는 쪽 멱등 키다
 * @param type         동의 유형 코드 ({@code MARKETING} 광고성 정보 · {@code MARKETING_NIGHT} 야간 광고성 정보)
 * @param agreed       동의면 true, 거부 · 철회면 false
 * @param termsVersion 그때 시행 중이던 마케팅 약관 버전
 * @param source       처리 경로 코드 ({@code SIGN_UP} · {@code SOCIAL_SIGN_UP} · {@code CONSENT_SETTINGS} · {@code PROFILE})
 * @param processedAt  처리 시각 (ISO-8601 UTC) — 통지의 "처리 일자"다
 */
public record MarketingConsentChangedMessage(String memberId, String agreementId, String type, boolean agreed, String termsVersion, String source,
                                             Instant processedAt) {

    /** 이벤트 종류 — 토픽 끝 토막. */
    public static final String EVENT_TYPE = "marketing-consent-changed";
    public static final int SCHEMA_VERSION = 1;
    /** 봉투 aggregateType. */
    public static final String AGGREGATE_TYPE = "member";
}
