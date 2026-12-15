package com.commercefoundry.domainlayer.conversation.application.model;

import java.time.Instant;

/**
 * 개선 목록의 다음 페이지 위치. 직전 페이지 마지막 피드백의 저장 작성 시각(마이크로초)과 아이디다.
 * 값 검증은 조회 경계에서 하고, 잘못된 값은 400 {@code SUPPORT_100} 으로 돌려보낸다.
 */
public record CsMessageFeedbackImprovementCursor(Instant createdAt, long id) {
}
