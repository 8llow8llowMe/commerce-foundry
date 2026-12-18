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
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(outcome, UnconfirmedReason.REFUND_IN_PROGRESS, "MANUAL_CONFIRMATION"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new PaymentManualNoRefundQueryResult(outcome, null, "MANUAL_CONFIRMATION").unconfirmedReason()).isNull();
    }

    @Test
    @DisplayName("UNCONFIRMED 는 안내 묶음이 반드시 있다")
    void unconfirmedRequiresReason() {
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(Outcome.UNCONFIRMED, null, "OTHER_CANCEL_PENDING"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentManualNoRefundQueryResult.unconfirmed(null, "OTHER_CANCEL_PENDING")).isInstanceOf(IllegalArgumentException.class);
        assertThat(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019"))
            .isEqualTo(new PaymentManualNoRefundQueryResult(Outcome.UNCONFIRMED, UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019"));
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
        assertThatThrownBy(() -> new PaymentManualNoRefundQueryResult(null, null, "CIRCUIT_OPEN")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PaymentManualNoRefundQueryResult.confirmed(null)).isInstanceOf(NullPointerException.class);
        assertThat(PaymentManualNoRefundQueryResult.isReasonCode(null)).isFalse();
    }
}
