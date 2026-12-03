package com.commercefoundry.domainlayer.conversation.application.info;

/** 신규 저장만 FAQ를 시도하며, 확정 단계는 저장 직후의 대화 버전을 확인한다. */
public record MessageAppendInfo(MessageInfo message, boolean inserted, Long conversationVersion) {
}
