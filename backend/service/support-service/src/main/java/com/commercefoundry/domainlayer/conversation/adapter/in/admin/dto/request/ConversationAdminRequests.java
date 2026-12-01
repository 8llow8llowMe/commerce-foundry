package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.ASSIGNEE;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.ASSIGNEE_MEMBER_ID;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.PAGE;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.SIZE;
import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.TARGET_STATUS;

import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public final class ConversationAdminRequests {

    private ConversationAdminRequests() {
    }

    @Getter
    @Setter
    public static class ListQuery {

        @Schema(description = "상담 상태, 기본 WAITING_AGENT(상담원 대기)")
        private ConversationStatus status;

        @Schema(description = "담당자 조건 — ME(내가 맡은 대화)만 쓸 수 있다", allowableValues = {"ME"})
        @Pattern(regexp = "ME", message = ASSIGNEE)
        private String assignee;

        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        @Min(value = 0, message = PAGE)
        private int page;

        @Schema(description = "페이지 크기 (1~100)", defaultValue = "20")
        @Min(value = 1, message = SIZE)
        @Max(value = 100, message = SIZE)
        private int size = 20;

        public ConversationAdminQuery toQuery() {
            return new ConversationAdminQuery(status, assignee != null, page, size);
        }
    }

    @JsonDeserialize(using = AssignmentDeserializer.class)
    public record Assignment(
        @Schema(description = "배정할 운영자 회원 아이디 (Snowflake 문자열)", example = "9007199254740993")
        @NotBlank(message = ASSIGNEE_MEMBER_ID)
        @Pattern(regexp = "[1-9][0-9]{0,18}", message = ASSIGNEE_MEMBER_ID)
        @DecimalMax(value = "9223372036854775807", message = ASSIGNEE_MEMBER_ID)
        String assigneeMemberId
    ) {
        public long toAssigneeMemberId() {
            return Long.parseLong(assigneeMemberId);
        }
    }

    public static final class AssignmentDeserializer extends ValueDeserializer<Assignment> {

        @Override
        public Assignment deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                return context.reportInputMismatch(Assignment.class, "Assignment body must be a JSON object");
            }
            JsonNode assigneeId = context.readTree(parser).get("assigneeMemberId");
            if (assigneeId != null && !assigneeId.isNull() && !assigneeId.isString()) {
                return context.reportInputMismatch(Assignment.class, "assigneeMemberId must be a JSON string");
            }
            return new Assignment(assigneeId == null ? null : assigneeId.asString(null));
        }

        @Override
        public Assignment getNullValue(DeserializationContext context) {
            return context.reportInputMismatch(Assignment.class, "Assignment body must be a JSON object");
        }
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

        public ConversationStatusChangeCommand toCommand() {
            return new ConversationStatusChangeCommand(status);
        }
    }

    /** 상담원 답장. 길이 · 공백 검증은 고객 메시지와 같은 정책(SUPPORT_113)이 맡는다. 로그에 본문을 남기지 않는다. */
    public record Message(
        @Schema(description = "본문 (1~2000자, 개인정보는 저장 때 가려진다)")
        String content
    ) {
        @Override
        public String toString() {
            return "Message[content=***]";
        }
    }
}
