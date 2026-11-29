package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.TARGET_STATUS;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

public final class ConversationAdminRequests {

    private ConversationAdminRequests() {
    }

    public record StatusChange(
        @Schema(description = "바꿀 상태 — RESOLVED(해결) 또는 CLOSED(종료)", allowableValues = {"RESOLVED", "CLOSED"})
        @NotNull(message = TARGET_STATUS)
        ConversationStatus status
    ) {
        @Schema(hidden = true)
        @AssertTrue(message = TARGET_STATUS)
        public boolean isTargetAllowed() {
            return status == null || status == ConversationStatus.RESOLVED || status == ConversationStatus.CLOSED;
        }
    }
}
