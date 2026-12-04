package com.commercefoundry.domainlayer.payment.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentLedgerQueryPort;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 정산 대사용 원장 조회 (#219) · 결제별 수수료용 아이디 묶음 조회 (#362) — 결제키 · 승인 범위 합집합, 취소 원장 합계, 질의 횟수. */
class PaymentLedgerProcessorTest {

    static final Instant FROM = Instant.parse("2026-11-19T15:00:00Z");
    static final Instant TO = Instant.parse("2026-11-20T15:00:00Z");
    static final Instant APPROVED_AT = Instant.parse("2026-11-20T01:00:00Z");

    @Test
    @DisplayName("결제키 조회와 승인 범위 조회의 합집합을 결제마다 한 번 · 취소 원장 합계(PG 취소 · 환불)와 묶는다 — 취소 조회는 한 번")
    void unionsAndAttachesCancelLedger() {
        Payment shared = done(9_000_000_001L, "tgen_ledger_proc_0001");
        Payment keyOnly = done(9_000_000_002L, "tgen_ledger_proc_0002");
        Payment rangeOnly = done(9_000_000_003L, "tgen_ledger_proc_0003");
        FakePort port = new FakePort(List.of(shared, keyOnly), List.of(shared, rangeOnly), List.of(
            new PaymentCancel(11L, shared.id(), krw(9_000), PaymentCancel.Status.SUCCEEDED),
            new PaymentCancel(12L, shared.id(), krw(1_000), PaymentCancel.Status.OFF_PG_REFUNDED),
            new PaymentCancel(13L, shared.id(), krw(500), PaymentCancel.Status.PENDING)));

        List<PaymentLedgerEntry> entries = new PaymentLedgerProcessor(port)
            .findForSettlement(List.of(shared.paymentKey(), keyOnly.paymentKey()), FROM, TO, CurrencyCode.KRW);

        assertThat(entries).extracting(entry -> entry.payment().id()).containsExactly(shared.id(), keyOnly.id(), rangeOnly.id());
        PaymentLedgerEntry first = entries.getFirst();
        assertThat(first.cancelLedger().pgCanceled()).isEqualTo(krw(9_000));
        assertThat(first.cancelLedger().refundedTotal()).isEqualTo(krw(10_000));
        assertThat(entries.get(1).cancelLedger().pgCanceled()).isEqualTo(krw(0));
        assertThat(port.cancelQueries).isEqualTo(1);
        assertThat(port.requestedCancelIds).containsExactlyInAnyOrder(shared.id(), keyOnly.id(), rangeOnly.id());
    }

    @Test
    @DisplayName("lastPgCancelAt — PG 취소로 센 행(SUCCEEDED · EXTERNAL_PG_REFUNDED)의 가장 늦은 updatedAt. PENDING · REJECTED · OFF_PG 는 보지 않는다")
    void lastPgCancelAtIsLatestUpdatedAtOfPgCancels() {
        Payment payment = done(9_000_000_001L, "tgen_ledger_proc_0001");
        Payment untouched = done(9_000_000_002L, "tgen_ledger_proc_0002");
        Payment onlyPending = done(9_000_000_003L, "tgen_ledger_proc_0003");
        Instant succeededAt = Instant.parse("2026-11-21T01:00:00Z");
        Instant externalAt = Instant.parse("2026-11-22T01:00:00Z");
        Instant later = Instant.parse("2026-11-23T01:00:00Z");
        FakePort port = new FakePort(List.of(payment, untouched, onlyPending), List.of(), List.of(
            new PaymentCancel(11L, payment.id(), krw(9_000), PaymentCancel.Status.SUCCEEDED, succeededAt, succeededAt),
            new PaymentCancel(12L, payment.id(), krw(1_000), PaymentCancel.Status.EXTERNAL_PG_REFUNDED, succeededAt, externalAt),
            new PaymentCancel(13L, payment.id(), krw(500), PaymentCancel.Status.PENDING, later, later),
            new PaymentCancel(14L, payment.id(), krw(700), PaymentCancel.Status.OFF_PG_REFUNDED, later, later),
            new PaymentCancel(15L, payment.id(), krw(800), PaymentCancel.Status.REJECTED, later, later),
            new PaymentCancel(16L, onlyPending.id(), krw(500), PaymentCancel.Status.PENDING, later, later)));

        List<PaymentLedgerEntry> entries = new PaymentLedgerProcessor(port).findForSettlement(
            List.of(payment.paymentKey(), untouched.paymentKey(), onlyPending.paymentKey()), FROM, TO, CurrencyCode.KRW);

        assertThat(entries).extracting(entry -> entry.payment().id()).containsExactly(payment.id(), untouched.id(), onlyPending.id());
        assertThat(entries.get(0).lastPgCancelAt()).isEqualTo(externalAt);
        assertThat(entries.get(0).cancelLedger().pgCanceled()).isEqualTo(krw(10_000));
        assertThat(entries.get(1).lastPgCancelAt()).isNull();
        assertThat(entries.get(2).lastPgCancelAt()).isNull();
        assertThat(entries.get(2).cancelLedger().pgCanceled()).isEqualTo(krw(0));
    }

    @Test
    @DisplayName("PG 취소 행의 updatedAt 을 모르면(null) lastPgCancelAt 도 모른다 — 대사가 유예 근거 없음으로 본다")
    void lastPgCancelAtIsNullWhenUpdatedAtUnknown() {
        Payment payment = done(9_000_000_001L, "tgen_ledger_proc_0001");
        FakePort port = new FakePort(List.of(payment), List.of(), List.of(
            new PaymentCancel(11L, payment.id(), krw(9_000), PaymentCancel.Status.SUCCEEDED)));

        List<PaymentLedgerEntry> entries = new PaymentLedgerProcessor(port).findForSettlement(List.of(payment.paymentKey()), FROM, TO, CurrencyCode.KRW);

        assertThat(entries.getFirst().lastPgCancelAt()).isNull();
        assertThat(entries.getFirst().cancelLedger().pgCanceled()).isEqualTo(krw(9_000));
    }

    @Test
    @DisplayName("결제키가 없으면 결제키 조회를 건너뛰고, 대상이 없으면 취소를 조회하지 않는다")
    void skipsEmptyQueries() {
        FakePort port = new FakePort(List.of(), List.of(), List.of());

        assertThat(new PaymentLedgerProcessor(port).findForSettlement(List.of(), FROM, TO, CurrencyCode.KRW)).isEmpty();
        assertThat(port.keyQueries).isZero();
        assertThat(port.cancelQueries).isZero();
    }

    @Test
    @DisplayName("취소 원장 통화가 결제 통화와 다르면 데이터 오류라 실패한다")
    void cancelCurrencyMismatchFails() {
        Payment payment = done(9_000_000_001L, "tgen_ledger_proc_0001");
        FakePort port = new FakePort(List.of(payment), List.of(), List.of(
            new PaymentCancel(11L, payment.id(), Money.of(100, CurrencyCode.USD), PaymentCancel.Status.SUCCEEDED)));

        assertThatThrownBy(() -> new PaymentLedgerProcessor(port).findForSettlement(List.of(payment.paymentKey()), FROM, TO, CurrencyCode.KRW))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("결제 아이디 묶음 (#362) — 있는 결제만 취소 원장 합계(PG 취소 누계)와 묶고, 취소는 찾은 결제 아이디로 한 번만 읽는다")
    void findsByPaymentIdsWithCancelLedger() {
        Payment canceled = done(9_000_000_001L, "tgen_ledger_proc_0001");
        Payment untouched = done(9_000_000_002L, "tgen_ledger_proc_0002");
        FakePort port = new FakePort(List.of(canceled, untouched), List.of(), List.of(
            new PaymentCancel(11L, canceled.id(), krw(9_000), PaymentCancel.Status.SUCCEEDED),
            new PaymentCancel(12L, canceled.id(), krw(1_000), PaymentCancel.Status.OFF_PG_REFUNDED),
            new PaymentCancel(13L, canceled.id(), krw(500), PaymentCancel.Status.PENDING)));

        List<PaymentLedgerEntry> entries = new PaymentLedgerProcessor(port).findByPaymentIds(List.of(untouched.id(), canceled.id(), 9_000_000_999L));

        assertThat(entries).extracting(entry -> entry.payment().id()).containsExactlyInAnyOrder(canceled.id(), untouched.id());
        PaymentLedgerEntry first = entries.stream().filter(entry -> entry.payment().id() == canceled.id()).findFirst().orElseThrow();
        assertThat(first.cancelLedger().pgCanceled()).isEqualTo(krw(9_000));
        assertThat(first.pgCancelPending()).isTrue();
        assertThat(entries.stream().filter(entry -> entry.payment().id() == untouched.id()).findFirst().orElseThrow().pgCancelPending()).isFalse();
        assertThat(port.idQueries).isEqualTo(1);
        assertThat(port.cancelQueries).isEqualTo(1);
        assertThat(port.requestedCancelIds).containsExactlyInAnyOrder(canceled.id(), untouched.id());
    }

    @Test
    @DisplayName("결제 아이디 묶음 (#362) — 빈 목록이면 질의하지 않고, 찾은 결제가 없으면 취소를 읽지 않는다")
    void findByPaymentIdsSkipsFollowUpQueries() {
        FakePort port = new FakePort(List.of(), List.of(), List.of());
        PaymentLedgerProcessor processor = new PaymentLedgerProcessor(port);

        assertThat(processor.findByPaymentIds(List.of())).isEmpty();
        assertThat(port.idQueries).isZero();
        assertThat(processor.findByPaymentIds(List.of(9_000_000_999L))).isEmpty();
        assertThat(port.idQueries).isEqualTo(1);
        assertThat(port.cancelQueries).isZero();
    }

    static Money krw(long amount) {
        return Money.of(amount, CurrencyCode.KRW);
    }

    static Payment done(long id, String paymentKey) {
        return Payment.ready(id, id + 1, 7_000_000_001L, krw(129_000), "생활한복 저고리")
            .startApproval(paymentKey, "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11", APPROVED_AT.minusSeconds(3))
            .approve(new PaymentApproval(paymentKey, PaymentMethod.CARD, null, APPROVED_AT, "DONE", krw(129_000), null));
    }

    static final class FakePort implements PaymentLedgerQueryPort {

        final List<Payment> byKeys;
        final List<Payment> byRange;
        final List<PaymentCancel> cancels;
        final List<Long> requestedCancelIds = new ArrayList<>();
        int keyQueries;
        int idQueries;
        int cancelQueries;

        FakePort(List<Payment> byKeys, List<Payment> byRange, List<PaymentCancel> cancels) {
            this.byKeys = byKeys;
            this.byRange = byRange;
            this.cancels = cancels;
        }

        @Override
        public List<Payment> findByPaymentKeys(Collection<String> paymentKeys) {
            keyQueries++;
            return byKeys.stream().filter(payment -> paymentKeys.contains(payment.paymentKey())).toList();
        }

        /** 결제키 조회 목록에 있는 결제를 아이디로 찾는다. */
        @Override
        public List<Payment> findByIds(Collection<Long> paymentIds) {
            idQueries++;
            return byKeys.stream().filter(payment -> paymentIds.contains(payment.id())).toList();
        }

        @Override
        public List<Payment> findApprovedBetween(Instant from, Instant to, CurrencyCode currency) {
            return byRange;
        }

        @Override
        public List<PaymentCancel> findCancelsByPaymentIds(Collection<Long> paymentIds) {
            cancelQueries++;
            requestedCancelIds.addAll(paymentIds);
            return cancels.stream().filter(cancel -> paymentIds.contains(cancel.paymentId())).toList();
        }
    }
}
