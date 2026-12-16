package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.FEEDBACK_MEMO;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.FEEDBACK_REASON;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 운영자 AI 답변 피드백 어드민 요청(#472). */
public final class CsMessageFeedbackAdminRequests {

    private CsMessageFeedbackAdminRequests() {
    }

    /**
     * 사유는 문자열로 받는다 — enum 으로 받으면 모르는 값이 역직렬화 오류(SUPPORT_100)가 되어 필드 코드 SUPPORT_125 를 낼 수 없다.
     * 메모 원문은 {@link #toString()} 에 넣지 않는다.
     */
    @Schema(description = "AI 답변 피드백 등록")
    public record Create(
        @Schema(description = "피드백 사유", requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"WRONG_ANSWER", "NO_EVIDENCE", "POLICY_VIOLATION"},
            example = "WRONG_ANSWER")
        @NotNull(message = FEEDBACK_REASON)
        @Pattern(regexp = "WRONG_ANSWER|NO_EVIDENCE|POLICY_VIOLATION", message = FEEDBACK_REASON)
        String reason,

        @Schema(description = "메모(선택). 입력 상한은 500자이고 1000자는 원문 방어 상한이다. 저장 전에 전화 · 이메일 같은 형식 있는 개인정보를 가리고 앞뒤 공백을 없앤다 — "
            + "가린 뒤 500자를 넘으면 400, 비면 메모 없음. 고객 이름 · 주소 · 주문번호는 자동으로 가려지지 않으니 적지 않는다(개선 목록으로 CS_READ 운영자에게 보인다)",
            example = "반품 기간을 잘못 안내함", nullable = true)
        @Size(max = 1000, message = FEEDBACK_MEMO)
        String memo
    ) {

        public CsMessageFeedbackReason toReason() {
            return CsMessageFeedbackReason.valueOf(reason);
        }

        @Override
        public String toString() {
            return "Create[reason=" + reason + ", memoPresent=" + (memo != null) + "]";
        }
    }
}
