package com.commercefoundry.domainlayer.order.application.port.out.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.Outcome;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentExternalRefundQueryResultTest {

    @Test
    @DisplayName("수동 환불 확정을 허락하는 값은 RECORDED · ALREADY_REFUNDED 둘뿐이다")
    void onlyRecordedAndAlreadyRefundedConfirm() {
        assertThat(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.PG, true, "PG_VERIFIED").isRefundConfirmed()).isTrue();
        assertThat(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, null, "CLAIM_ALREADY_RECORDED").isRefundConfirmed()).isTrue();
        assertThat(PaymentExternalRefundQueryResult.alreadyRefunded("CLAIM_REFUND_SUCCEEDED").isRefundConfirmed()).isTrue();
        for (UnconfirmedReason reason : UnconfirmedReason.values()) {
            assertThat(PaymentExternalRefundQueryResult.unconfirmed(reason, "OTHER_CANCEL_PENDING").isRefundConfirmed()).isFalse();
        }
        assertThat(PaymentExternalRefundQueryResult.unavailable("CIRCUIT_OPEN").isRefundConfirmed()).isFalse();
    }

    @Test
    @DisplayName("경로는 RECORDED 에만, 안내 묶음은 UNCONFIRMED 에만 싣는다 — 어긋나면 만들지 않는다")
    void channelAndUnconfirmedReasonBelongToTheirOutcome() {
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.RECORDED, null, null, null, "PG_VERIFIED")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.ALREADY_REFUNDED, ManualRefundChannel.PG, null, null, "CLAIM_REFUND_SUCCEEDED"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.UNCONFIRMED, null, null, null, "OTHER_CANCEL_PENDING"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.UNAVAILABLE, null, null, UnconfirmedReason.WAITING, "CIRCUIT_OPEN"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.RECORDED, ManualRefundChannel.PG, null, UnconfirmedReason.WAITING, "PG_VERIFIED"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentExternalRefundQueryResult.recorded(null, null, "PG_VERIFIED")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentExternalRefundQueryResult.unconfirmed(null, "OTHER_CANCEL_PENDING")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("대조 여부(pgReconciled)는 RECORDED 에만 싣고, 대조 없는 기록(false)은 결제사 밖 환불뿐이다 — 모름(null)은 그대로 둔다 (#879)")
    void pgReconciledBelongsToRecorded() {
        assertThat(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, false, "UNRECONCILED_EVIDENCE").pgReconciled()).isFalse();
        assertThat(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.PG, null, "PG_VERIFIED").pgReconciled()).isNull();
        assertThatThrownBy(() -> PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.PG, false, "CLAIM_ALREADY_RECORDED"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.ALREADY_REFUNDED, null, true, null, "CLAIM_REFUND_SUCCEEDED"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(Outcome.UNCONFIRMED, null, false, UnconfirmedReason.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "lower_case", "1STARTS_WITH_DIGIT", "WITH SPACE", "LINE\r\nBREAK", "A_REASON_CODE_THAT_IS_LONGER_THAN_FORTY_CHARS"})
    @DisplayName("사유 코드는 대문자 · 숫자 · 밑줄 40자 이하 코드 모양만 받는다 — 원격 임의 문자열을 싣지 않는다")
    void reasonCodeMustBeCodeShaped(String reasonCode) {
        assertThat(PaymentExternalRefundQueryResult.isReasonCode(reasonCode)).isFalse();
        assertThatThrownBy(() -> PaymentExternalRefundQueryResult.unavailable(reasonCode)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("결과 · 사유 코드가 없으면 만들지 않는다")
    void outcomeAndReasonCodeAreRequired() {
        assertThatThrownBy(() -> new PaymentExternalRefundQueryResult(null, null, null, null, "CIRCUIT_OPEN")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> PaymentExternalRefundQueryResult.unavailable(null)).isInstanceOf(NullPointerException.class);
        assertThat(PaymentExternalRefundQueryResult.isReasonCode(null)).isFalse();
    }
}
