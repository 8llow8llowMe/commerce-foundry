package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAuthorizationResponse;
import java.time.Instant;

public interface SocialAccountWebUseCase {
    SocialAccountsResponse list(long memberId);

    /** @param accessIssuedAt 부른 access 토큰의 {@code iat}. 비밀번호 재설정 전 토큰이면 거절한다 (#1879) */
    SocialAuthorizationResponse authorize(long memberId, Instant accessIssuedAt, String provider, String currentPassword);

    /** @param accessIssuedAt {@link #authorize} 와 같다 */
    SocialAccountsResponse link(long memberId, Instant accessIssuedAt, String provider, String code, String state, String verifier);
}
