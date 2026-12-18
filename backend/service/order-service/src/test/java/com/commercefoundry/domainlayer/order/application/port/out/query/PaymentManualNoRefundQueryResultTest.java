package com.commercefoundry.domainlayer.order.application.port.out.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.Outcome;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.UnconfirmedReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentManualNoRefundQueryResultTest {

    @Test
    @DisplayName("취소 거절을 허락하는 값은 CONFIRMED 하나다 — 환불됨 · 미확정 묶음 전부 · 결과 없음은 거절을 막는다")
    void onlyConfirmedAllowsRejection() {
        assertThat(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION").isConfirmed()).isTrue();
        assertThat(PaymentManualNoRefundQueryResult.refunded("CLAIM_REFUND_SUCCEEDED").isConfirmed()).isFalse();
        for (UnconfirmedReason reason : UnconfirmedReason.values()) {
            assertThat(PaymentManualNoRefundQueryResult.unconfirmed(reason, "PAYMENT_019").isConfirmed()).isFalse();
        }
        assertThat(PaymentManualNoRefundQueryResult.unavailable("CIRCUIT_OPEN").isConfirmed()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = "UNCONFIRMED", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("안내 묶음은 UNCONFIRMED 에만 싣는다 — 다른 결과에 묶음이 있으면 만들지 않는다")
    void unconfirmedReasonOnlyForUnconfirmed(Outcome outcome) {
        Boolean sealed = outcome == Outcome.CONFIRMED ? Boolean.TRUE : null;
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(outcome, UnconfirmedReason.REFUND_IN_PROGRESS, "MANUAL_CONFIRMATION", sealed))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new PaymentManualNoRefundQueryResult(outcome, null, "MANUAL_CONFIRMATION", sealed).unconfirmedReason()).isNull();
    }

    @Test
    @DisplayName("UNCONFIRMED 는 안내 묶음이 반드시 있다")
    void unconfirmedRequiresReason() {
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.UNCONFIRMED, null, "OTHER_CANCEL_PENDING", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentManualNoRefundQueryResult.unconfirmed(null, "OTHER_CANCEL_PENDING")).isInstanceOf(IllegalArgumentException.class);
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019"))
            .isEqualTo(new PaymentManualNoRefundQueryResult(Outcome.UNCONFIRMED, UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019", null));
    }

    @Test
    @DisplayName("paymentSealed — 확정은 항상 true, 4xx 미확정 · 환불됨 · 결과 없음은 null, 200 미확정은 응답 값 그대로(true · false · null)다")
    void paymentSealedFollowsOutcome() {
        assertThat(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION").paymentSealed()).isTrue();
        assertThat(PaymentManualNoRefundQueryResult.refunded("CLAIM_REFUND_SUCCEEDED").paymentSealed()).isNull();
        assertThat(PaymentManualNoRefundQueryResult.unavailable("CIRCUIT_OPEN").paymentSealed()).isNull();
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019").paymentSealed()).isNull();
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.REFUND_IN_PROGRESS, "OTHER_CANCEL_PENDING", true).paymentSealed()).isTrue();
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.REFUND_IN_PROGRESS, "OTHER_CANCEL_PENDING", false).paymentSealed()).isFalse();
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.REFUND_IN_PROGRESS, "OTHER_CANCEL_PENDING", null).paymentSealed()).isNull();
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.REFUND_IN_PROGRESS, "OTHER_CANCEL_PENDING", true).isConfirmed())
            .as("봉인돼 있어도 미확정은 거절을 허락하지 않는다").isFalse();
    }

    @Test
    @DisplayName("paymentSealed 가 결과와 어긋나면 만들지 않는다 — 봉인 아닌 확정 · 봉인 값이 있는 환불됨 · 결과 없음")
    void paymentSealedMustMatchOutcome() {
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.CONFIRMED, null, "MANUAL_CONFIRMATION", false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.CONFIRMED, null, "MANUAL_CONFIRMATION", null))
            .isInstanceOf(IllegalArgumentException.class);
        for (Boolean sealed : new Boolean[] {true, false}) {
            assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.REFUNDED, null, "CLAIM_REFUND_SUCCEEDED", sealed))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.UNAVAILABLE, null, "CIRCUIT_OPEN", sealed))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "lower_case", "1STARTS_WITH_DIGIT", "WITH SPACE", "LINE\r\nBREAK", "A_REASON_CODE_THAT_IS_LONGER_THAN_FORTY_CHARS", "메모 원문"})
    @DisplayName("사유 코드는 대문자 · 숫자 · 밑줄 40자 이하 코드 모양만 받는다 — 원격 임의 문자열 · 메모를 싣지 않는다")
    void reasonCodeMustBeCodeShaped(String reasonCode) {
        assertThat(PaymentManualNoRefundQueryResult.isReasonCode(reasonCode)).isFalse();
        assertThatThrownBy(() -> PaymentManualNoRefundQueryResult.unavailable(reasonCode)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("결과 · 사유 코드가 없으면 만들지 않는다")
    void outcomeAndReasonCodeAreRequired() {
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(null, null, "CIRCUIT_OPEN", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PaymentManualNoRefundQueryResult.confirmed(null)).isInstanceOf(NullPointerException.class);
        assertThat(PaymentManualNoRefundQueryResult.isReasonCode(null)).isFalse();
    }
}
