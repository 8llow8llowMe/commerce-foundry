package com.commercefoundry.domainlayer.member.application.info;

import com.commercefoundry.domainlayer.member.domain.model.Member;

/**
 * 비밀번호를 바꾼 고객 (#1894).
 *
 * @param socialAccountsUnlinked 이번 재설정이 실제로 지운 소셜 연결이 있는가
 */
public record CustomerPasswordResetInfo(Member customer, boolean socialAccountsUnlinked) {
}
