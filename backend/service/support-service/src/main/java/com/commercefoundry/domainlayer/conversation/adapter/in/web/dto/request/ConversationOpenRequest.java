package com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import io.swagger.v3.oas.annotations.media.Schema;

/** 상담 열기 요청 (#470 B2b-2). 이미 열린 대화가 있으면 그 대화의 언어를 그대로 쓴다. */
public record ConversationOpenRequest(
    @Schema(description = "새 대화의 상담 언어 — 이미 열린 대화가 있으면 쓰지 않는다", allowableValues = {"KO", "EN"}, requiredMode = Schema.RequiredMode.REQUIRED)
    ConversationLocale locale
) {
    public ConversationOpenCommand toCommand() {
        return new ConversationOpenCommand(locale);
    }
}
