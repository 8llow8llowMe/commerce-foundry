package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.time.Duration;
import java.util.List;

/** 고객 비밀번호 재설정 메일 (#1879). 실패는 원문 없는 {@code CUSTOMER_PASSWORD_RESET_UNAVAILABLE} 하나다. */
public interface CustomerPasswordResetMailPort {

    /**
     * 재설정 링크. 비밀번호를 바꾸면 연결된 간편 로그인이 모두 해제된다는 안내를 링크보다 먼저 싣는다 (#1894).
     *
     * @param validFor 링크 유효 시간 — 본문 안내에 쓴다
     */
    void send(String recipient, String resetLink, Duration validFor);

    /**
     * 소셜 전용 계정에 링크 대신 보내는 간편 로그인 안내 (#1894).
     *
     * @param providers 가입에 쓴 제공자. 비어 있으면 제공자 이름 없이 안내한다
     */
    void sendSocialLoginNotice(String recipient, List<SocialProvider> providers);
}
