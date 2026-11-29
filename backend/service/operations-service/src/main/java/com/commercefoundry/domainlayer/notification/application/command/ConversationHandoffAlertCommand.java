package com.commercefoundry.domainlayer.notification.application.command;

import java.time.Instant;
import java.util.Objects;

/**
 * 받은 상담원 이관 요청 (#471-B2). 고객 정보 없이 아이디 · 시각만 갖는다.
 *
 * @param conversationId 대화 아이디 — 알림 링크 · 재이관 억제 키
 * @param handoffId      이관 회차 아이디 — 중복 방지 키
 * @param requestedAt    이관 요청 시각
 */
public record ConversationHandoffAlertCommand(long conversationId, long handoffId, Instant requestedAt) {
    public ConversationHandoffAlertCommand {
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (conversationId <= 0 || handoffId <= 0) {
            throw new IllegalArgumentException("Conversation and handoff ids must be positive");
        }
    }
}
