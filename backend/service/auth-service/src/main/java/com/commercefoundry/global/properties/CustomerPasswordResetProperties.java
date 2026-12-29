package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 고객 비밀번호 재설정 ({@code auth.customer-password-reset.*}, #1879). 기본 꺼짐이고, 켜면 필수값을 기동 때 검사한다.
 * SMTP 접속 정보 · 발신자는 운영자 재설정(#589)과 같은 환경변수를 읽지만 켜짐은 따로다 — 운영자 기능이 꺼져 있어도 켤 수 있다.
 *
 * @param resetUrl     스토어프론트 재설정 화면의 고정 HTTPS 주소
 * @param emailHashKey 이메일 단위 시도 제한의 HMAC 키 (base64 32바이트 이상). 로그인 시도 제한과 같은 {@code AUTH_LOGIN_GUARD_HASH_KEY} 를 쓰며,
 *                     로그인 시도 제한이 꺼져 있어도 이 기능을 켜면 필수다
 * @param tokenTtl     링크 유효 시간. 기본 30분, 15분~60분 — 이메일 단위 창(15분)보다 짧으면 남이 한도를 채운 동안 쓸 수 있는 링크가 없어진다
 */
@ConfigurationProperties("auth.customer-password-reset")
public record CustomerPasswordResetProperties(
    boolean enabled, String resetUrl, String smtpHost, int smtpPort, String smtpUsername, String smtpPassword, String sender, String emailHashKey, Duration tokenTtl
) {

    static final Duration MIN_TOKEN_TTL = Duration.ofMinutes(15);
    static final Duration MAX_TOKEN_TTL = Duration.ofMinutes(60);

    public CustomerPasswordResetProperties {
        tokenTtl = tokenTtl == null ? Duration.ofMinutes(30) : tokenTtl;
        if (tokenTtl.compareTo(MIN_TOKEN_TTL) < 0 || tokenTtl.compareTo(MAX_TOKEN_TTL) > 0) {
            throw PasswordResetMailSettings.invalid();
        }
        if (enabled) {
            PasswordResetMailSettings.require(resetUrl, smtpHost, smtpPort, smtpUsername, smtpPassword, sender);
            AuthLoginGuardProperties.decodedKey(emailHashKey);
        }
    }

    /** 회원가입 이메일 인증도 기존 SMTP 접속 설정과 발신자를 사용한다. */
    public void requireMailTransport() {
        PasswordResetMailSettings.requireTransport(smtpHost, smtpPort, smtpUsername, smtpPassword, sender);
    }

    /** 이메일 HMAC 키 바이트. 규칙에 맞지 않으면 {@link IllegalArgumentException} — 값 자체는 메시지에 넣지 않는다. */
    public byte[] emailHashKeyBytes() {
        return AuthLoginGuardProperties.decodedKey(emailHashKey);
    }

    /** SMTP 자격 · 키를 싣지 않는다 — 바인딩 오류 · 디버그 로그로 새지 않게. */
    @Override
    public String toString() {
        return "CustomerPasswordResetProperties[enabled=" + enabled + ", tokenTtl=" + tokenTtl + "]";
    }
}
