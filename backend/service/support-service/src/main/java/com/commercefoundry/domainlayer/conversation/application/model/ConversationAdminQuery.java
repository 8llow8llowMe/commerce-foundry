package com.commercefoundry.domainlayer.conversation.application.model;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;

/**
 * 어드민 상담 큐 조회 조건. status 가 null 이면 상담원 대기(WAITING_AGENT), mine 이면 요청한 운영자가 담당인 대화만.
 */
public record ConversationAdminQuery(ConversationStatus status, boolean mine, int page, int size) {
}
