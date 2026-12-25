package com.commercefoundry.domainlayer.member.application.port.in;

public interface CustomerPasswordResetWebUseCase {

    /** 재설정 링크 메일을 요청한다. 가입 여부 · 계정 종류 · 발송 결과를 알리지 않는다. */
    void requestLink(String email, String clientSubject);

    /** 메일 링크의 토큰으로 비밀번호를 바꾸고 그 고객의 refresh 토큰을 모두 폐기한다. */
    void reset(String token, String newPassword, String clientSubject);
}
