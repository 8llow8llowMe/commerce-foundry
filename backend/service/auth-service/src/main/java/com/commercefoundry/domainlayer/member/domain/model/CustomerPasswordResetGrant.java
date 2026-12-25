package com.commercefoundry.domainlayer.member.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Objects;

/**
 * 고객 비밀번호 재설정 링크 하나의 권한 (#1879). 운영자 링크({@link AdminPasswordResetGrant})와 타입 · 저장 키를 모두 나눠 서로 바꿔 쓰지 못한다.
 *
 * <p>링크를 만들 때의 비밀번호 해시에 묶는다. 비밀번호가 바뀌면 남은 링크가 모두 무효가 되고, 이름 · 마케팅 동의 같은 다른 변경은 링크를 무효로 만들지 않는다 —
 * 회원 버전에 묶으면 세션을 쥔 사람이 프로필을 거듭 바꿔 주인의 재설정을 계속 막을 수 있다. 토큰 원문 · 이메일 · 비밀번호 해시는 저장하지 않는다.
 *
 * @param passwordFingerprint 저장된 비밀번호 해시(BCrypt)의 SHA-256, base64url 43자
 */
public record CustomerPasswordResetGrant(long memberId, String passwordFingerprint) {

    public CustomerPasswordResetGrant {
        Objects.requireNonNull(passwordFingerprint, "passwordFingerprint");
        if (!passwordFingerprint.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("passwordFingerprint 모양이 다르다");
        }
    }

    public static CustomerPasswordResetGrant of(Member member) {
        return new CustomerPasswordResetGrant(member.id(), fingerprint(member.passwordHash()));
    }

    /** 같은 회원이고 비밀번호가 링크를 만들 때 그대로다. */
    public boolean matches(Member member) {
        return member.id() == memberId && passwordFingerprint.equals(fingerprint(member.passwordHash()));
    }

    private static String fingerprint(String passwordHash) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(passwordHash.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
