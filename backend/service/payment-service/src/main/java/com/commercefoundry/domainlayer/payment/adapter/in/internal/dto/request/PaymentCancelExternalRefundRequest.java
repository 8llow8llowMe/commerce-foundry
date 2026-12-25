package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentValidationMessage;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.shared.commerce.CurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * 외부 확인 환불 기록 요청 (#693). 주문 · 금액 · 통화는 order-service 가 접수 때 클레임에 저장한 값이다 — 다시 계산하지 않는다.
 * 거래키는 받지 않는다(저장은 별도 이슈). {@code actorId} 이하 네 칸은 PG 로 대조할 수 없는 결제의 PG 밖 환불 근거다(#879) — 전부 보내거나 전부 비운다.
 * {@code refundedOn} 을 날짜 타입으로 받지 않는다 — 역직렬화 오류가 받은 값을 되풀이하지 않게 검증기가 문자열을 본다.
 * {@code channel} 은 문자열로 받아 검증한다 — 없거나 {@code PG} · {@code OFF_PG} 가 아니면 400 {@code PAYMENT_124} 다(역직렬화 폴백 100 으로 새지 않게).
 */
@ValidRefundEvidence
@Schema(description = "외부 확인 환불 기록 요청")
public record PaymentCancelExternalRefundRequest(

    @Schema(description = "클레임이 속한 주문 아이디 (문자열로 보내도 된다)", example = "4611686018427387905", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = PaymentValidationMessage.ORDER_ID_REQUIRED)
    @Positive(message = PaymentValidationMessage.ORDER_ID_POSITIVE)
    Long orderId,

    @Schema(description = "접수 때 클레임에 저장한 환불액 — 최소 화폐 단위 정수", example = "129000")
    @Positive(message = PaymentValidationMessage.AMOUNT_VALUE_POSITIVE)
    long amount,

    @Schema(description = "환불 통화", example = "KRW")
    @NotNull(message = PaymentValidationMessage.CURRENCY_REQUIRED)
    CurrencyCode currency,

    @Schema(description = "운영자가 신고한 환불 경로 — PG(PG 상점관리자에서 환불) | OFF_PG(계좌 송금 등 PG 밖 환불)", example = "PG",
        allowableValues = {"PG", "OFF_PG"}, requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = PaymentValidationMessage.EXTERNAL_REFUND_CHANNEL_INVALID)
    @Pattern(regexp = "PG|OFF_PG", message = PaymentValidationMessage.EXTERNAL_REFUND_CHANNEL_INVALID)
    String channel,

    @Schema(description = "환불을 확정한 관리자 아이디", example = "4611686018427387908", nullable = true)
    @JsonDeserialize(using = PaymentManualNoRefundRequest.ExactLong.class)
    Long actorId,

    @Schema(description = "환불 확정 사유. 개인정보 · 계좌번호 입력 금지", example = "계좌 송금으로 환불", nullable = true)
    @JsonDeserialize(using = PaymentManualNoRefundRequest.TextOnly.class)
    String reason,

    @Schema(description = "환불일 (YYYY-MM-DD)", example = "2026-12-01", nullable = true)
    @JsonDeserialize(using = PaymentManualNoRefundRequest.TextOnly.class)
    String refundedOn,

    @Schema(description = "이체 확인번호 — 영문 · 숫자 · 하이픈 50자 이하, 영문이나 숫자 하나 이상", example = "TEST-0001", nullable = true)
    @JsonDeserialize(using = PaymentManualNoRefundRequest.TextOnly.class)
    String transferReference
) {

    /** 검증을 통과한 뒤에만 부른다. */
    public Channel channelValue() {
        return Channel.valueOf(channel);
    }

    /** 검증을 통과한 뒤에만 부른다. 근거가 없으면 null 이다. */
    public UnreconciledRefundEvidence.Statement evidenceValue() {
        return hasEvidence() ? new UnreconciledRefundEvidence.Statement(actorId, reason, parseDate(refundedOn), transferReference) : null;
    }

    boolean hasEvidence() {
        return actorId != null || reason != null || refundedOn != null || transferReference != null;
    }

    /** YYYY-MM-DD 만 받는다. 형식이 다르거나 달력에 없는 날짜면 null 이다. */
    static LocalDate parseDate(String value) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException notOnCalendar) {
            return null;
        }
    }

    /** 사유 · 환불일 · 이체 확인번호는 싣지 않는다. */
    @Override
    public String toString() {
        return "PaymentCancelExternalRefundRequest[orderId=%s, amount=%s, currency=%s, channel=%s, evidence=%s]"
            .formatted(orderId, amount, currency, channel, hasEvidence() ? "present" : "absent");
    }
}
