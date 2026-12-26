package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.port.out.LoginAttemptCounterPort;
import com.commercefoundry.domainlayer.member.domain.model.*;
import com.commercefoundry.global.properties.AuthLoginGuardProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SocialAccountReauthenticationProcessor {
    private final MemberLoginProcessor login;
    private final LoginAttemptCounterPort attempts;
    private final LoginAttemptPolicy policy;
    private final AuthLoginGuardProperties properties;

    // Count before BCrypt. Failed and over-limit attempts never reset or extend the fixed window.
    // 소셜 전용 계정(#1894)은 계수 · 비교 전에 거절한다 — 맞을 수 없는 비밀번호로 LOGIN 창을 쓰지 않고, 화면이 이유를 안내할 수 있게.
    /** @return 비밀번호를 비교한 회원. 연결 해제(#1895)는 회원 행을 잠근 뒤 해시가 이 값 그대로인지 다시 본다 */
    public Member authenticate(long memberId, String password) {
        Member member = login.findCustomer(memberId).orElseThrow(() -> new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED));
        if (member.isSocialOnly()) {
            throw new MemberException(MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        }
        if (!properties.enabled()) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_UNAVAILABLE);
        }
        LoginAttemptOutcome outcome = attempts.record(AttemptKind.LOGIN, member.email(), policy.window());
        if (outcome.exceeds(policy.maxAttempts())) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_LIMITED);
        }
        boolean acceptable = password != null && password.length() <= 64;
        try {
            login.authenticate(java.util.Optional.of(member), acceptable ? password : "oversized-password-placeholder");
            if (!acceptable) {
                throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
            }
        } catch (MemberException failed) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        }
        attempts.reset(AttemptKind.LOGIN, member.email());
        return member;
    }
}
