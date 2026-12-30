package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.RETENTION_HOLD_REASON;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.RETENTION_HOLD_RELEASE_REASON;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 대화별 보존 보류 어드민 요청(#470). 사유는 문자열로 받는다 — enum 으로 받으면 모르는 값이 역직렬화 오류(SUPPORT_100)가 되어 필드 코드를 낼 수 없다.
 */
public final class ConversationRetentionHoldAdminRequests {

    private ConversationRetentionHoldAdminRequests() {
    }

    @Schema(name = "ConversationRetentionHoldPlaceRequest", description = "보존 보류 걸기")
    public record Place(
        @Schema(description = "보류 사유", requiredMode = Schema.RequiredMode.REQUIRED,
            allowableValues = {"CUSTOMER_DISPUTE", "PAYMENT_DISPUTE", "LEGAL_REQUEST", "INCIDENT_INVESTIGATION"}, example = "CUSTOMER_DISPUTE")
        @NotNull(message = RETENTION_HOLD_REASON)
        @Pattern(regexp = "CUSTOMER_DISPUTE|PAYMENT_DISPUTE|LEGAL_REQUEST|INCIDENT_INVESTIGATION", message = RETENTION_HOLD_REASON)
        String reason
    ) {

        public ConversationRetentionHoldReason toReason() {
            return ConversationRetentionHoldReason.valueOf(reason);
        }
    }

    @Schema(name = "ConversationRetentionHoldReleaseRequest", description = "보존 보류 풀기")
    public record Release(
        @Schema(description = "해제 사유", requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"REASON_ENDED", "PLACED_BY_MISTAKE"},
            example = "REASON_ENDED")
        @NotNull(message = RETENTION_HOLD_RELEASE_REASON)
        @Pattern(regexp = "REASON_ENDED|PLACED_BY_MISTAKE", message = RETENTION_HOLD_RELEASE_REASON)
        String reason
    ) {

        public ConversationRetentionHoldReleaseReason toReason() {
            return ConversationRetentionHoldReleaseReason.valueOf(reason);
        }
    }
}
