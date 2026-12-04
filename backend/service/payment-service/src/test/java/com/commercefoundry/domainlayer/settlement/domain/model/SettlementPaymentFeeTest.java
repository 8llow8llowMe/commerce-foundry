package com.commercefoundry.domainlayer.settlement.domain.model;

import static com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus.CONFIRMED;
import static com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus.PROVISIONAL;
import static com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 결제별 수수료 판정 표 (#362, {@code payment-guide.md} §10 "결제별 수수료 조회"). 결제키 · 거래키는 형식만 흉내 낸 합성 값이다. */
class SettlementPaymentFeeTest {

    static final long PAYMENT_ID = 9_000_000_001L;
    static final String KEY = "tgen_payment_fee_0001";
    static final LocalDate APPROVED_DAY = LocalDate.parse("2026-11-20");
    static final LocalDate CANCELED_DAY = LocalDate.parse("2026-11-22");
    static final Map<LocalDate, SettlementDayStatus> BOTH_RECONCILED = Map.of(APPROVED_DAY, SettlementDayStatus.RECONCILED,
        CANCELED_DAY, SettlementDayStatus.RECONCILED);

    @Test
    @DisplayName("수집된 거래가 없으면 UNAVAILABLE · 금액 null — 결제키가 없는 결제(승인 전)도 같다")
    void noItemsIsUnavailable() {
        SettlementPaymentFee fee = assess(KEY, CurrencyCode.KRW, 0, List.of(), BOTH_RECONCILED, false);
        SettlementPaymentFee noKey = assess(null, CurrencyCode.KRW, 0, List.of(), Map.of(), false);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, UNAVAILABLE, null, CurrencyCode.KRW));
        assertThat(noKey.status()).isEqualTo(UNAVAILABLE);
        assertThat(noKey.feeAmount()).isNull();
    }

    @Test
    @DisplayName("KRW · 거래 매출일이 모두 대사 완료 · 미해결 불일치 없음 · 승인 수집 · 취소 반영 → CONFIRMED, 금액은 수수료 합")
    void reconciledKrwIsConfirmed() {
        SettlementPaymentFee fee = assess(KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870)), BOTH_RECONCILED, false);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, CONFIRMED, 3_870L, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("승인 + 취소 수수료 합은 부호 그대로다 — 취소 거래의 수수료 환급(음수)이 빠지고, 합이 음수여도 그대로 낸다")
    void approvalAndCancelFeesAreSummedWithSign() {
        SettlementPaymentFee partial = assess(KEY, CurrencyCode.KRW, 29_000,
            List.of(approval("tx-1", 129_000, 3_870), cancel("tx-2", CANCELED_DAY, 29_000, -870)), BOTH_RECONCILED, false);
        SettlementPaymentFee negative = assess(KEY, CurrencyCode.KRW, 129_000,
            List.of(approval("tx-1", 129_000, 0), cancel("tx-2", CANCELED_DAY, 129_000, -500)), BOTH_RECONCILED, false);

        assertThat(partial).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, CONFIRMED, 3_000L, CurrencyCode.KRW));
        assertThat(negative).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, CONFIRMED, -500L, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("거래 매출일 하나라도 대사 완료가 아니면(COLLECTED · 행 없음) PROVISIONAL — 금액은 그대로 낸다")
    void unreconciledDayIsProvisional() {
        List<PgSettlementItem> items = List.of(approval("tx-1", 129_000, 3_870), cancel("tx-2", CANCELED_DAY, 29_000, -870));

        SettlementPaymentFee collected = assess(KEY, CurrencyCode.KRW, 29_000, items,
            Map.of(APPROVED_DAY, SettlementDayStatus.RECONCILED, CANCELED_DAY, SettlementDayStatus.COLLECTED), false);
        SettlementPaymentFee missingDay = assess(KEY, CurrencyCode.KRW, 29_000, items, Map.of(APPROVED_DAY, SettlementDayStatus.RECONCILED), false);

        assertThat(collected).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, PROVISIONAL, 3_000L, CurrencyCode.KRW));
        assertThat(missingDay.status()).isEqualTo(PROVISIONAL);
    }

    @Test
    @DisplayName("그 결제키에 미해결 불일치가 있으면 PROVISIONAL")
    void openMismatchIsProvisional() {
        SettlementPaymentFee fee = assess(KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870)), BOTH_RECONCILED, true);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, PROVISIONAL, 3_870L, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("PG 결과를 모르는 취소(PENDING)가 있으면 다른 조건이 다 맞아도 PROVISIONAL — PG 에서는 이미 취소됐을 수 있다")
    void pendingCancelIsProvisional() {
        SettlementPaymentFee fee = SettlementPaymentFee.assess(PAYMENT_ID, KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870)),
            BOTH_RECONCILED, false, true);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, PROVISIONAL, 3_870L, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("USD 는 대사하지 않아(#738) 매출일 상태와 무관하게 늘 PROVISIONAL — 금액은 USD 수수료 합")
    void usdIsAlwaysProvisional() {
        PgSettlementItem usd = new PgSettlementItem("tx-usd", KEY, null, APPROVED_DAY, null, SettlementPaymentMethod.CARD, 8_950, 260, 8_690,
            CurrencyCode.USD, false, null);

        SettlementPaymentFee fee = assess(KEY, CurrencyCode.USD, 0, List.of(usd), BOTH_RECONCILED, false);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, PROVISIONAL, 260L, CurrencyCode.USD));
    }

    @Test
    @DisplayName("거래 통화가 결제 통화와 다르면 UNAVAILABLE · 금액 null — 다른 통화를 합치지 않는다")
    void currencyMismatchIsUnavailable() {
        PgSettlementItem usd = new PgSettlementItem("tx-usd", KEY, null, APPROVED_DAY, null, SettlementPaymentMethod.CARD, 8_950, 260, 8_690,
            CurrencyCode.USD, false, null);

        SettlementPaymentFee fee = assess(KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870), usd), BOTH_RECONCILED, false);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, UNAVAILABLE, null, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("승인 거래가 수집되지 않고 취소 거래만 있으면 PROVISIONAL — 대사가 판정을 미뤄 불일치가 남지 않는 틈이다")
    void cancelOnlyIsProvisional() {
        SettlementPaymentFee fee = assess(KEY, CurrencyCode.KRW, 29_000, List.of(cancel("tx-2", CANCELED_DAY, 29_000, -870)), BOTH_RECONCILED, false);

        assertThat(fee).isEqualTo(new SettlementPaymentFee(PAYMENT_ID, PROVISIONAL, -870L, CurrencyCode.KRW));
    }

    @Test
    @DisplayName("PG 취소합 < 우리 PG 취소 누계면 PROVISIONAL(PG 반영 전 — 유예 동안 불일치가 없다), 같거나 PG 가 앞서면 다른 조건대로 CONFIRMED")
    void ledgerCancelNotYetInPgIsProvisional() {
        List<PgSettlementItem> approvalOnly = List.of(approval("tx-1", 129_000, 3_870));

        assertThat(assess(KEY, CurrencyCode.KRW, 29_000, approvalOnly, BOTH_RECONCILED, false).status()).isEqualTo(PROVISIONAL);
        assertThat(assess(KEY, CurrencyCode.KRW, 29_000, List.of(approval("tx-1", 129_000, 3_870), cancel("tx-2", CANCELED_DAY, 29_000, -870)),
            BOTH_RECONCILED, false).status()).isEqualTo(CONFIRMED);
        assertThat(assess(KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870), cancel("tx-2", CANCELED_DAY, 29_000, -870)),
            BOTH_RECONCILED, false).status()).isEqualTo(CONFIRMED);
    }

    @Test
    @DisplayName("다른 결제키 거래가 섞이거나 결제키 없는 결제에 거래가 오면 실패한다 · 음수 취소 누계도 실패한다")
    void invalidInputsFail() {
        PgSettlementItem other = new PgSettlementItem("tx-9", "tgen_payment_fee_other", null, APPROVED_DAY, null, SettlementPaymentMethod.CARD, 1_000, 30,
            970, CurrencyCode.KRW, false, null);

        assertThatThrownBy(() -> assess(KEY, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870), other), BOTH_RECONCILED, false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> assess(null, CurrencyCode.KRW, 0, List.of(approval("tx-1", 129_000, 3_870)), BOTH_RECONCILED, false))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> assess(KEY, CurrencyCode.KRW, -1, List.of(), BOTH_RECONCILED, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("UNAVAILABLE 에만 금액이 없다 — 어긋난 조합은 만들 수 없다")
    void amountPresenceFollowsStatus() {
        assertThatThrownBy(() -> new SettlementPaymentFee(PAYMENT_ID, UNAVAILABLE, 0L, CurrencyCode.KRW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementPaymentFee(PAYMENT_ID, CONFIRMED, null, CurrencyCode.KRW)).isInstanceOf(IllegalArgumentException.class);
    }

    private static SettlementPaymentFee assess(String paymentKey, CurrencyCode currency, long ledgerPgCanceled, List<PgSettlementItem> items,
        Map<LocalDate, SettlementDayStatus> days, boolean openMismatch) {
        return SettlementPaymentFee.assess(PAYMENT_ID, paymentKey, currency, ledgerPgCanceled, items, days, openMismatch, false);
    }

    private static PgSettlementItem approval(String transactionKey, long amount, long fee) {
        return new PgSettlementItem(transactionKey, KEY, "9000000001", APPROVED_DAY, APPROVED_DAY.plusDays(3), SettlementPaymentMethod.CARD, amount, fee,
            amount - fee, CurrencyCode.KRW, false, null);
    }

    private static PgSettlementItem cancel(String transactionKey, LocalDate soldDate, long canceledAmount, long fee) {
        return new PgSettlementItem(transactionKey, KEY, "9000000001", soldDate, soldDate.plusDays(3), SettlementPaymentMethod.CARD, -canceledAmount, fee,
            -canceledAmount - fee, CurrencyCode.KRW, true, null);
    }
}
