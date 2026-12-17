package com.commercefoundry.domainlayer.conversation.application.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 장기 미수락 관측(#471)의 다음 페이지 커서 — 직전 응답 마지막 항목의 (이관 요청 시각, 대화 아이디). 이 키보다 뒤인 행부터 이어 읽는다.
 * 저장 시각이 마이크로초라 받은 시각을 마이크로초로 버린다 — 응답에 실린 값과 저장 행이 같은 정밀도여야 경계에서 행을 다시 읽거나 건너뛰지 않는다.
 */
public record HandoffObservationCursor(Instant handoffRequestedAt, long conversationId) {

    public HandoffObservationCursor {
        Objects.requireNonNull(handoffRequestedAt, "handoffRequestedAt");
        if (conversationId <= 0) {
            throw new IllegalArgumentException("conversationId 는 양수입니다.");
        }
        handoffRequestedAt = handoffRequestedAt.truncatedTo(ChronoUnit.MICROS);
    }
}
