package com.commercefoundry.global.properties;

import java.net.URI;

/** 운영자(#589) · 고객(#1879) 재설정이 켜졌을 때 같이 쓰는 필수값 검사. 거절한 값은 메시지 · 원인 어디에도 싣지 않는다. */
final class PasswordResetMailSettings {

    private static final String INVALID = "비밀번호 재설정 설정을 확인해 주세요";

    private PasswordResetMailSettings() {
    }

    /** 화면 주소는 호스트가 있는 HTTPS 이고 userinfo · query · fragment 가 없어야 한다 — 링크의 fragment 는 서버가 붙인다. */
    static void require(String resetUrl, String smtpHost, int smtpPort, String smtpUsername, String smtpPassword, String sender) {
        requireTransport(smtpHost, smtpPort, smtpUsername, smtpPassword, sender);
        if (blank(resetUrl)) {
            throw invalid();
        }
        URI uri;
        try {
            uri = URI.create(resetUrl);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
            || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid();
        }
    }

    static void requireTransport(String smtpHost, int smtpPort, String smtpUsername, String smtpPassword, String sender) {
        if (blank(smtpHost) || smtpPort < 1 || smtpPort > 65535 || blank(smtpUsername)
            || blank(smtpPassword) || blank(sender) || !sender.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw invalid();
        }
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException(INVALID);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank() || value.contains("${");
    }
}
