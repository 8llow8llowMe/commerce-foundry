package com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.ANSWER_MESSAGE_ID;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/** 고객 해결 확인 요청(#1783). 화면에 보인 마지막 AI 답변을 함께 보내 지난 답변을 확인하는 일을 막는다. */
public record ConversationResolveRequest(
    @Schema(description = "해결됐다고 확인할 AI 답변 아이디 (Snowflake 문자열). 대화의 마지막 메시지여야 한다", example = "9007199254740993",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @NotBlank(message = ANSWER_MESSAGE_ID)
    @Pattern(regexp = "[1-9][0-9]{0,18}", message = ANSWER_MESSAGE_ID)
    @DecimalMax(value = "9223372036854775807", message = ANSWER_MESSAGE_ID)
    @JsonDeserialize(using = StringIdDeserializer.class)
    String answerMessageId
) {
    public long toAnswerMessageId() {
        return Long.parseLong(answerMessageId);
    }

    /** JSON 숫자는 자바스크립트에서 아이디 정밀도를 잃은 값일 수 있어 문자열만 받는다. */
    static final class StringIdDeserializer extends ValueDeserializer<String> {

        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(String.class, "answerMessageId must be a JSON string");
            }
            return parser.getString();
        }
    }
}
