package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountDisconnectionResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAuthorizationResponse;
import java.time.Instant;

public interface SocialAccountWebUseCase {
    SocialAccountsResponse list(long memberId);

    /** @param accessIssuedAt 부른 access 토큰의 {@code iat}. 비밀번호 재설정(#1879)이나 연결 해제(#1895) 전 토큰이면 거절한다 */
    SocialAuthorizationResponse authorize(long memberId, Instant accessIssuedAt, String provider, String currentPassword);

    /** @param accessIssuedAt {@link #authorize} 와 같다 */
    SocialAccountsResponse link(long memberId, Instant accessIssuedAt, String provider, String code, String state, String verifier);

    /**
     * 연결을 해제한다. 연결을 지웠으면 현재 기기를 포함한 모든 refresh 토큰을 폐기하고, 연결돼 있지 않았으면 그대로 둔다 (#1895).
     *
     * @param accessIssuedAt {@link #authorize} 와 같다
     */
    SocialAccountDisconnectionResponse disconnect(long memberId, Instant accessIssuedAt, String provider, String currentPassword);
}
