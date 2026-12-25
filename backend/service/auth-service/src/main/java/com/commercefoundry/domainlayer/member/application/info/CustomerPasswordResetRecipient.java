package com.commercefoundry.domainlayer.member.application.info;

import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.List;

/**
 * 재설정 요청에 메일로 답할 고객 (#1894). 소셜 전용 계정({@link Member#isSocialOnly})은 링크 대신 간편 로그인 안내를 받는다.
 *
 * @param socialProviders 안내 메일에 적을 제공자. 소셜 전용 계정일 때만 채우고, 연결이 하나도 없으면 비어 있다
 */
public record CustomerPasswordResetRecipient(Member customer, List<SocialProvider> socialProviders) {
}
