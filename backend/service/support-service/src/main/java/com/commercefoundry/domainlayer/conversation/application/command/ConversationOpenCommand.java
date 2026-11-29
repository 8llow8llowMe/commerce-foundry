package com.commercefoundry.domainlayer.conversation.application.command;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;

/** 고객 상담 열기(#470 B2b-2) — 새로 만들 때의 언어. 비어 있으면 Processor 가 400 SUPPORT_111 로 막는다. */
public record ConversationOpenCommand(ConversationLocale locale) {
}
