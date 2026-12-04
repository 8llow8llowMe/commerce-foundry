package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentLedgerQueryPort;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정산 대사(#219, {@code payment-guide.md} §10) · 결제별 수수료 조회(#362)가 읽는 원장 — 결제 시도와 그 취소 원장 합계({@link PaymentCancelLedger}).
 * 다른 컨텍스트(settlement)의 Facade 만 부른다 ({@code architecture-guide.md} §3 컨텍스트 간 의존 규칙). 읽기 전용이고 결제 상태를 바꾸지 않는다.
 */
@Component
@RequiredArgsConstructor
public class PaymentLedgerProcessor {

    private final PaymentLedgerQueryPort ledgerQueryPort;

    /**
     * 결제키가 {@code paymentKeys} 에 있거나 PG 승인 시각이 {@code [approvedFrom, approvedTo)} 이고 통화가 {@code currency} 인 결제 시도의 합집합을 취소 원장 합계와 묶는다.
     * 결제키 조회는 통화로 거르지 않는다 — 다른 통화 결제를 걸러 낼지는 호출자가 정한다. 질의는 결제키 · 기간 · 취소 IN 절 각 한 번(목록이 길면 조각마다)이다.
     * 각 결제의 {@code lastPgCancelAt} 은 PG 취소로 센 행({@code SUCCEEDED} · {@code EXTERNAL_PG_REFUNDED}) 중 가장 늦은 {@code updatedAt} 이다.
     *
     * <p>전파는 기본 REQUIRED 다 — 호출자(정산 Facade 의 대사 트랜잭션)가 열어 둔 트랜잭션이 있으면 그 안에 참여하고, 없으면 이 메서드가 읽기 전용 트랜잭션을 연다.
     * 한 트랜잭션(READ COMMITTED — 문장 단위 스냅숏)이라 질의 사이에 커밋된 취소는 이번 대사에 안 보일 수 있다. 그 어긋남은 다음 재대사가 바로잡는다.
     *
     * @throws IllegalArgumentException 취소 원장 행의 통화가 결제 통화와 다를 때 — 데이터 오류라 조용히 넘기지 않는다({@link PaymentCancelLedger#of})
     */
    @Transactional(readOnly = true)
    public List<PaymentLedgerEntry> findForSettlement(Collection<String> paymentKeys, Instant approvedFrom, Instant approvedTo, CurrencyCode currency) {
        Map<Long, Payment> payments = new LinkedHashMap<>();
        if (!paymentKeys.isEmpty()) {
            ledgerQueryPort.findByPaymentKeys(paymentKeys).forEach(payment -> payments.put(payment.id(), payment));
        }
        ledgerQueryPort.findApprovedBetween(approvedFrom, approvedTo, currency).forEach(payment -> payments.putIfAbsent(payment.id(), payment));
        if (payments.isEmpty()) {
            return List.of();
        }
        Map<Long, List<PaymentCancel>> cancelsByPayment = ledgerQueryPort.findCancelsByPaymentIds(payments.keySet()).stream()
            .collect(Collectors.groupingBy(PaymentCancel::paymentId));
        return payments.values().stream().map(payment -> toEntry(payment, cancelsByPayment.getOrDefault(payment.id(), List.of()))).toList();
    }

    /**
     * 결제 아이디 묶음의 원장 — 결제별 수수료 조회(#362)가 결제와 그 PG 취소 누계를 읽는다. 없는 아이디는 빠지고 순서는 보장하지 않는다(호출자가 요청 순서로 맞춘다).
     * 질의는 결제 IN 절 · 취소 IN 절 각 한 번(목록이 길면 조각마다)이고, 결제가 하나도 없으면 취소를 조회하지 않는다. 통화로 거르지 않는다.
     * 전파는 {@link #findForSettlement} 와 같다 — 호출자 트랜잭션이 있으면 참여한다.
     *
     * @throws IllegalArgumentException 취소 원장 행의 통화가 결제 통화와 다를 때 — 데이터 오류라 조용히 넘기지 않는다({@link PaymentCancelLedger#of})
     */
    @Transactional(readOnly = true)
    public List<PaymentLedgerEntry> findByPaymentIds(Collection<Long> paymentIds) {
        if (paymentIds.isEmpty()) {
            return List.of();
        }
        List<Payment> payments = ledgerQueryPort.findByIds(paymentIds);
        if (payments.isEmpty()) {
            return List.of();
        }
        Map<Long, List<PaymentCancel>> cancelsByPayment = ledgerQueryPort.findCancelsByPaymentIds(payments.stream().map(Payment::id).toList()).stream()
            .collect(Collectors.groupingBy(PaymentCancel::paymentId));
        return payments.stream().map(payment -> toEntry(payment, cancelsByPayment.getOrDefault(payment.id(), List.of()))).toList();
    }

    private static PaymentLedgerEntry toEntry(Payment payment, List<PaymentCancel> cancels) {
        Instant lastPgCancelAt = cancels.stream()
            .filter(cancel -> cancel.status().reducesPgBalance())
            .map(PaymentCancel::updatedAt)
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .orElse(null);
        boolean pgCancelPending = cancels.stream().anyMatch(cancel -> cancel.status() == PaymentCancel.Status.PENDING);
        return new PaymentLedgerEntry(payment, PaymentCancelLedger.of(cancels, payment.amount().currency()), lastPgCancelAt, pgCancelPending);
    }
}
