package com.commercefoundry.domainlayer.member.application.port.out;

import java.time.Duration;

/** 고객 비밀번호 재설정 메일 (#1879). 실패는 원문 없는 {@code CUSTOMER_PASSWORD_RESET_UNAVAILABLE} 하나다. */
public interface CustomerPasswordResetMailPort {

    /** @param validFor 링크 유효 시간 — 본문 안내에 쓴다 */
    void send(String recipient, String resetLink, Duration validFor);
}
