package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 상담 실시간 연결 권한 (#470 PR-1a) — 1회용 60초 WebSocket 티켓에 묶인 대화와 주체. 회원이면 {@code memberId}, 비회원이면 비회원 세션 아이디 · 만료 시각이다
 * (둘 중 하나만). 이름 · 연락처 · 토큰 원문은 담지 않는다.
 *
 * @param guestExpiresAt 비회원 세션 절대 만료 — 연결 수명이 이 시각을 넘지 않는다
 */
public record ConversationStreamGrant(long conversationId, Long memberId, Long guestSessionId, Instant guestExpiresAt) {

    public ConversationStreamGrant {
        if (conversationId <= 0) {
            throw new IllegalArgumentException("대화 아이디는 양수여야 합니다.");
        }
        if ((memberId == null) == (guestSessionId == null)) {
            throw new IllegalArgumentException("회원 · 비회원 중 하나만 있어야 합니다.");
        }
        if (guestSessionId != null) {
            Objects.requireNonNull(guestExpiresAt, "guestExpiresAt");
        }
    }

    public static ConversationStreamGrant member(long conversationId, long memberId) {
        return new ConversationStreamGrant(conversationId, memberId, null, null);
    }

    public static ConversationStreamGrant guest(long conversationId, long guestSessionId, Instant guestExpiresAt) {
        return new ConversationStreamGrant(conversationId, null, guestSessionId, guestExpiresAt);
    }

    public boolean guest() {
        return guestSessionId != null;
    }

    /** 저장 값 — {@code c=<대화>;m=<회원>} 또는 {@code c=<대화>;g=<비회원 세션>;e=<만료 epoch 초>}. */
    public String encode() {
        return guest() ? "c=" + conversationId + ";g=" + guestSessionId + ";e=" + guestExpiresAt.getEpochSecond()
            : "c=" + conversationId + ";m=" + memberId;
    }

    /** @throws IllegalArgumentException 형식이 아니다 */
    public static ConversationStreamGrant decode(String value) {
        String[] parts = value.split(";");
        long conversationId = Long.parseLong(field(parts[0], "c"));
        if (parts.length == 2) {
            return member(conversationId, Long.parseLong(field(parts[1], "m")));
        }
        if (parts.length == 3) {
            return guest(conversationId, Long.parseLong(field(parts[1], "g")), Instant.ofEpochSecond(Long.parseLong(field(parts[2], "e"))));
        }
        throw new IllegalArgumentException("연결 권한 형식이 아닙니다.");
    }

    private static String field(String part, String name) {
        if (!part.startsWith(name + "=")) {
            throw new IllegalArgumentException("연결 권한 형식이 아닙니다.");
        }
        return part.substring(name.length() + 1);
    }
}
