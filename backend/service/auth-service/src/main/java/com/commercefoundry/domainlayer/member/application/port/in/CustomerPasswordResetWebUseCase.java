package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.CustomerPasswordResetResponse;

public interface CustomerPasswordResetWebUseCase {

    /** 재설정 메일을 요청한다. 소셜 전용 계정에는 링크 대신 안내가 간다. 가입 여부 · 계정 종류 · 발송 결과를 알리지 않는다. */
    void requestLink(String email, String clientSubject);

    /** 메일 링크의 토큰으로 비밀번호를 바꾸고 그 고객의 소셜 연결과 refresh 토큰을 모두 없앤다. */
    CustomerPasswordResetResponse reset(String token, String newPassword, String clientSubject);
}
