package com.commercefoundry.domainlayer.member.application.info;

/** @param nightAgreed 야간 광고성 정보 수신 (#230 C2) — 마케팅 동의가 false 면 false */
public record MemberMarketingConsentInfo(long memberId, boolean marketingAgreed, boolean nightAgreed) {

    public MemberMarketingConsentInfo(long memberId, boolean marketingAgreed) {
        this(memberId, marketingAgreed, false);
    }
}
