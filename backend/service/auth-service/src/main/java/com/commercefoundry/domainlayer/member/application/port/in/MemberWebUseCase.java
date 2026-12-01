package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.MemberProfileResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SignUpResponse;
import com.commercefoundry.domainlayer.member.application.command.MemberProfileUpdateCommand;
import com.commercefoundry.domainlayer.member.application.command.SignUpCommand;

public interface MemberWebUseCase {

    /**
     * 고객 회원가입. 이미 가입된 이메일은 {@code AUTH_002}(409) 다.
     * 같은 이메일의 가입 시도가 허용 횟수를 넘으면 {@code AUTH_041}(429, {@code LoginAttemptLimitedException}) 이다 (#66 — 계수기 장애면 세지 않고 통과).
     */
    SignUpResponse signUp(SignUpCommand command);

    /** 내 정보. 회원이 없으면 {@code AUTH_003}(404) 다. */
    MemberProfileResponse getMyProfile(long memberId);

    /** 내 정보 부분 수정. 수정 충돌은 {@code AUTH_004}(409) 다. */
    MemberProfileResponse updateMyProfile(long memberId, MemberProfileUpdateCommand command);

    /**
     * 광고성 정보 수신 동의 저장 (#230 C2). 바뀐 유형만 이력을 남기고, 같은 값이면 남기지 않는다(멱등). 회원이 없으면 {@code AUTH_003}(404),
     * 동시 저장 충돌은 {@code AUTH_004}(409) 다.
     */
    com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.MarketingConsentResponse updateMyMarketingConsent(long memberId,
        com.commercefoundry.domainlayer.member.application.command.MarketingConsentUpdateCommand command);

    /** 기한이 지난 수신 동의를 재확인한다. 현재 수신 동의가 없거나 주기가 지나지 않았으면 그대로 성공한다. */
    void reconfirmMyMarketingConsent(long memberId);
}
