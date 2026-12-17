package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import java.time.Instant;

/** 상담원 대기(WAITING_AGENT) 대화의 아이디와 이관 요청 시각 (#471, 장기 미수락 관측). */
public record WaitingHandoffQueryResult(long conversationId, Instant handoffRequestedAt) {
}
