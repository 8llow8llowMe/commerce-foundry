package com.commercefoundry.domainlayer.member.domain.model;

/**
 * 광고성 정보 수신 동의 · 거부 · 철회가 어디서 처리됐는지 (#230 C3a). 처리 결과 통지(#230 C3b)가 문구 · 대상 판정에 쓴다 — 예를 들어 가입 때 거부한 것을 통지할지는 C3b 의 결정이다.
 */
public enum MarketingConsentSource {
    /** 이메일 회원가입의 선택 동의 */
    SIGN_UP,
    /** 소셜 회원가입의 선택 동의 */
    SOCIAL_SIGN_UP,
    /** 수신 동의 관리 화면({@code PUT /api/v1/members/me/marketing-consent}) */
    CONSENT_SETTINGS,
    /** 내 정보 수정의 마케팅 수신 칸 */
    PROFILE
}
