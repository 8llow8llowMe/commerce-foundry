package com.commercefoundry.domainlayer.member.application.info;

import java.time.Instant;

/**
 * 광고성 정보 수신 동의 저장 결과 (#230 C2) — 처리 결과 안내에 쓴다.
 *
 * @param changed 이력을 남겼으면 true. 같은 값이면 false
 * @param processedAt 처리 시각. 바뀐 것이 없으면 null
 */
public record MarketingConsentInfo(boolean marketingAgreed, boolean nightAgreed, boolean changed, Instant processedAt) {
}
