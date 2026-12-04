package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentValidationMessage;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence.Source;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public record PaymentManualNoRefundRequest(
    @NotNull(message = PaymentValidationMessage.ORDER_ID_REQUIRED)
    @Positive(message = PaymentValidationMessage.ORDER_ID_POSITIVE)
    @JsonDeserialize(using = ExactLong.class)
    Long orderId,

    @Positive(message = PaymentValidationMessage.AMOUNT_VALUE_POSITIVE)
    @JsonDeserialize(using = ExactLong.class)
    long amount,

    @NotNull(message = PaymentValidationMessage.CURRENCY_REQUIRED)
    CurrencyCode currency,

    @NotNull(message = PaymentValidationMessage.MANUAL_SEAL_ACTOR_INVALID)
    @Positive(message = PaymentValidationMessage.MANUAL_SEAL_ACTOR_INVALID)
    @JsonDeserialize(using = ExactLong.class)
    Long actorId,

    @NotNull(message = PaymentValidationMessage.MANUAL_SEAL_SOURCE_INVALID)
    @Pattern(regexp = "PG_CONSOLE", message = PaymentValidationMessage.MANUAL_SEAL_SOURCE_INVALID)
    String source,

    @NotBlank(message = PaymentValidationMessage.MANUAL_SEAL_MEMO_INVALID)
    @Size(max = ManualNoRefundEvidence.MEMO_MAX_LENGTH, message = PaymentValidationMessage.MANUAL_SEAL_MEMO_INVALID)
    @Pattern(regexp = ManualNoRefundEvidence.MEMO_PATTERN, message = PaymentValidationMessage.MANUAL_SEAL_MEMO_INVALID)
    @JsonDeserialize(using = TextOnly.class)
    String memo
) {
    /** 식별자의 정수 문자열은 허용하고 소수나 과학적 표기법은 원장 값으로 변환하지 않는다. */
    public static final class ExactLong extends ValueDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT) {
                return parser.getLongValue();
            }
            if (parser.currentToken() == JsonToken.VALUE_STRING && parser.getString().matches("-?(0|[1-9][0-9]{0,18})")) {
                try {
                    return Long.parseLong(parser.getString());
                } catch (NumberFormatException overflow) {
                    throw new IllegalArgumentException("Integer is outside the long range");
                }
            }
            throw new IllegalArgumentException("Integer token required");
        }
    }

    public static final class TextOnly extends ValueDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw new IllegalArgumentException("Text token required");
            }
            return parser.getString();
        }
    }

    public Source sourceValue() {
        return Source.valueOf(source);
    }

    @Override
    public String toString() {
        return "PaymentManualNoRefundRequest[orderId=%s, amount=%s, currency=%s]".formatted(orderId, amount, currency);
    }
}
