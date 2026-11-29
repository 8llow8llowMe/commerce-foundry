package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 쇼핑몰마다 다른 상담 운영 정책. 브랜드 특화 값을 코드에 고정하지 않는다.
 *
 * @param guestHandoff 비회원이 상담원 이관을 요청할 수 있는지(기본 꺼짐). 진입만 막는다 — 이미 이관된 비회원 대화는 꺼진 뒤에도 소유자가 계속 쓴다(#471)
 */
@ConfigurationProperties(prefix = "store.support")
public record SupportStoreProperties(boolean guestHandoff) {
}
