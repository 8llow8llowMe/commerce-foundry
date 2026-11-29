package com.commercefoundry.domainlayer.member.application.info;

import java.time.Instant;

/**
 * 수신 동의 재확인 대상 한 명 (#230 C2) — 회원 아이디와 최신 마케팅 동의 시각뿐이다(연락처 · 이름 없음).
 *
 * @param agreedAt 최신 마케팅 동의 시각
 */
public record MarketingReconfirmTargetInfo(long memberId, Instant agreedAt) {
}
