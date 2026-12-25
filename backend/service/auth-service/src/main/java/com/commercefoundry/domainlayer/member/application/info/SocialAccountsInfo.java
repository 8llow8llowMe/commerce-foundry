package com.commercefoundry.domainlayer.member.application.info;

import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.List;

/**
 * 회원의 소셜 연결 상태.
 *
 * @param passwordEnabled 비밀번호를 쓰는 계정인가 (#1894). false 면 소셜 전용 계정이라 연결을 더하거나 뺄 수 없다
 */
public record SocialAccountsInfo(boolean passwordEnabled, List<SocialProvider> providers) {
}
