package com.commercefoundry.domainlayer.member.domain.model;

/**
 * 회원 동의 유형. 동의 이력({@code member_agreement})의 유형 칸이다.
 *
 * <p>값을 더하거나 빼면 {@code member_agreement.agreement_type} 의 check 제약도 바꾼다 ({@code coding-conventions.md} §9-8).
 */
public enum AgreementType {

    /** 이용약관 — 가입 필수. */
    TERMS_OF_SERVICE(true),
    /** 개인정보 수집 · 이용 — 가입 필수. */
    PRIVACY_POLICY(true),
    /** 마케팅 정보 수신 — 선택. 내 정보에서 바꿀 수 있다. */
    MARKETING(false, true),
    /**
     * 야간(기본 21:00~08:00) 광고성 정보 수신 — 선택, 마케팅 수신 동의와 별개의 동의다(#230 C2, 정보통신망법 §50③). 마케팅 동의가 있을 때만 동의할 수 있고
     * 마케팅을 철회하면 함께 철회된다. 가입 때는 받지 않는다 — 동의 화면에서만 바꾼다. 약관 버전은 마케팅 약관 버전을 쓴다.
     */
    MARKETING_NIGHT(false, false);

    private final boolean required;
    private final boolean atSignUp;

    AgreementType(boolean required) {
        this(required, true);
    }

    AgreementType(boolean required, boolean atSignUp) {
        this.required = required;
        this.atSignUp = atSignUp;
    }

    /** 가입하려면 반드시 동의해야 하는가. */
    public boolean required() {
        return required;
    }

    /** 가입 때 이력을 남기는 유형인가. */
    public boolean atSignUp() {
        return atSignUp;
    }
}
