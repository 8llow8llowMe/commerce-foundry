package com.commercefoundry.domainlayer.settlement.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFee;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 결제별 수수료 조회 Processor (#362) — 요청 순서 · 중복 제거 · 없는 아이디 제외, 질의 횟수(묶음마다 한 번), 대사하는 통화의 매출일만 읽기. */
class SettlementPaymentFeeProcessorTest {

    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    static final Instant APPROVED_AT = Instant.parse("2026-11-20T01:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-22T00:00:00Z");

    final SettlementItemRepositoryPort itemPort = mock(SettlementItemRepositoryPort.class);
    final SettlementMismatchRepositoryPort mismatchPort = mock(SettlementMismatchRepositoryPort.class);
    final SettlementDayRepositoryPort dayPort = mock(SettlementDayRepositoryPort.class);
    final SettlementPaymentFeeProcessor processor = new SettlementPaymentFeeProcessor(itemPort, mismatchPort, dayPort, new PaymentSettlementProperties(true));

    @Test
    @DisplayName("요청 순서(중복 제거)로 결제마다 한 항목 · 없는 아이디는 빠진다 — 거래 · 불일치 · 매출일은 묶음마다 한 번만 읽는다")
    void assessesInRequestOrderWithBulkReads() {
        Payment confirmed = approved(9_000_000_001L, "tgen_fee_proc_0001", CurrencyCode.KRW);
        Payment withOpenMismatch = approved(9_000_000_002L, "tgen_fee_proc_0002", CurrencyCode.KRW);
        Payment notStarted = Payment.ready(9_000_000_003L, 9_000_000_004L, 7_000_000_001L, Money.of(129_000, CurrencyCode.KRW), "생활한복 저고리");
        given(itemPort.findByPaymentKeys(anyCollection())).willReturn(List.of(item("tx-1", confirmed.paymentKey(), CurrencyCode.KRW, 3_870),
            item("tx-2", withOpenMismatch.paymentKey(), CurrencyCode.KRW, 1_000)));
        SettlementMismatch cleared = mismatch(1L, confirmed).autoClear(NOW);
        given(mismatchPort.findByPaymentKeys(anyCollection())).willReturn(List.of(cleared, mismatch(2L, withOpenMismatch)));
        given(dayPort.findBySoldDates(anyCollection(), eq(CurrencyCode.KRW))).willReturn(List.of(reconciledDay()));

        List<SettlementPaymentFee> fees = processor.assess(List.of(withOpenMismatch.id(), confirmed.id(), 9_000_000_999L, notStarted.id(), confirmed.id()),
            List.of(entry(confirmed), entry(withOpenMismatch), entry(notStarted)));

        assertThat(fees).containsExactly(
            new SettlementPaymentFee(withOpenMismatch.id(), SettlementPaymentFeeStatus.PROVISIONAL, 1_000L, CurrencyCode.KRW),
            new SettlementPaymentFee(confirmed.id(), SettlementPaymentFeeStatus.CONFIRMED, 3_870L, CurrencyCode.KRW),
            new SettlementPaymentFee(notStarted.id(), SettlementPaymentFeeStatus.UNAVAILABLE, null, CurrencyCode.KRW));
        verify(itemPort, times(1)).findByPaymentKeys(Set.of(confirmed.paymentKey(), withOpenMismatch.paymentKey()));
        verify(mismatchPort, times(1)).findByPaymentKeys(Set.of(confirmed.paymentKey(), withOpenMismatch.paymentKey()));
        verify(dayPort, times(1)).findBySoldDates(Set.of(SOLD_DATE), CurrencyCode.KRW);
    }

    @Test
    @DisplayName("대사하지 않는 통화(USD) 거래만 있으면 매출일을 읽지 않는다 — USD 는 늘 잠정이다")
    void usdOnlyDoesNotReadDays() {
        Payment usd = approved(9_000_000_011L, "tgen_fee_proc_0011", CurrencyCode.USD);
        given(itemPort.findByPaymentKeys(anyCollection())).willReturn(List.of(item("tx-usd", usd.paymentKey(), CurrencyCode.USD, 260)));
        given(mismatchPort.findByPaymentKeys(anyCollection())).willReturn(List.of());

        List<SettlementPaymentFee> fees = processor.assess(List.of(usd.id()), List.of(entry(usd)));

        assertThat(fees).containsExactly(new SettlementPaymentFee(usd.id(), SettlementPaymentFeeStatus.PROVISIONAL, 260L, CurrencyCode.USD));
        verify(dayPort, never()).findBySoldDates(anyCollection(), any());
    }

    @Test
    @DisplayName("찾은 결제가 없으면 정산 표를 하나도 읽지 않는다")
    void noPaymentsReadsNothing() {
        assertThat(processor.assess(List.of(9_000_000_999L), List.of())).isEmpty();

        verifyNoInteractions(itemPort, mismatchPort, dayPort);
    }

    @Test
    @DisplayName("기능 플래그를 그대로 알려 준다 — 기본 OFF")
    void settlementEnabledFollowsFlag() {
        assertThat(processor.settlementEnabled()).isTrue();
        assertThat(new SettlementPaymentFeeProcessor(itemPort, mismatchPort, dayPort, new PaymentSettlementProperties(false)).settlementEnabled()).isFalse();
    }

    /** 새 결제는 KRW 만 만들 수 있어({@code Payment.ready}) USD 는 저장된 결제를 읽어 온 모양(정식 생성자)으로 금액만 바꿔 만든다. */
    private static Payment approved(long id, String paymentKey, CurrencyCode currency) {
        Money krw = Money.of(129_000, CurrencyCode.KRW);
        Payment p = Payment.ready(id, id + 1, 7_000_000_001L, krw, "생활한복 저고리")
            .startApproval(paymentKey, "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11", APPROVED_AT.minusSeconds(3))
            .approve(new PaymentApproval(paymentKey, PaymentMethod.CARD, null, APPROVED_AT, "DONE", krw, null));
        if (currency == CurrencyCode.KRW) {
            return p;
        }
        return new Payment(p.id(), p.orderId(), p.memberId(), p.pgOrderId(), p.gateway(), Money.of(8_950, currency), p.orderName(), p.status(), p.paymentKey(),
            p.method(), p.easyPayProvider(), p.pgStatus(), p.approvalStartedAt(), p.approvedAt(), p.failureCode(), p.failureMessage(), p.unknownReason(),
            p.orderSynced(), p.orderSyncFailureCode(), p.abortReason(), p.approvalIdempotencyKey(), p.partialCancelable(), p.version());
    }

    private static PaymentLedgerEntry entry(Payment payment) {
        CurrencyCode currency = payment.amount().currency();
        return new PaymentLedgerEntry(payment, new PaymentCancelLedger(Money.zero(currency), Money.zero(currency)), null);
    }

    private static PgSettlementItem item(String transactionKey, String paymentKey, CurrencyCode currency, long fee) {
        return new PgSettlementItem(transactionKey, paymentKey, null, SOLD_DATE, null, SettlementPaymentMethod.CARD, 129_000, fee, 129_000 - fee, currency,
            false, APPROVED_AT);
    }

    private static SettlementMismatch mismatch(long id, Payment payment) {
        return SettlementMismatch.open(id, SOLD_DATE, new SettlementDetection(payment.paymentKey(), payment.id(), SettlementMismatchType.AMOUNT, 129_000, 100_000),
            CurrencyCode.KRW, NOW);
    }

    private static SettlementDay reconciledDay() {
        return new SettlementDay(21L, SOLD_DATE, SettlementDayStatus.RECONCILED, 2, 258_000, 4_870, 253_130, CurrencyCode.KRW, 1, NOW, NOW, 7_001L, NOW, 2L);
    }
}
