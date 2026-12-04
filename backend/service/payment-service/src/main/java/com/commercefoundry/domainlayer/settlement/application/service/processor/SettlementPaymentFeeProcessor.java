package com.commercefoundry.domainlayer.settlement.application.service.processor;

import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFee;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementReconciliation;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 결제별 PG 수수료 조회 (#362, {@code payment-guide.md} §10 "결제별 수수료 조회") — operations 공헌이익 리포트가 결제 아이디 묶음으로 부른다. 읽기만 한다.
 * 결제 원장(payment 결제 시도 · 취소 원장)은 Facade 가 payment Processor 로 읽어 domain 으로 넘긴다({@code architecture-guide.md} §3 컨텍스트 간 의존 규칙).
 * 판정은 {@link SettlementPaymentFee#assess} 한 곳이다.
 *
 * <p>질의는 거래 · 불일치 · 매출일 IN 절 한 번씩(목록이 길면 조각마다)이다 — 결제마다 따로 읽지 않는다. 결제가 하나도 없으면 아무 표도 읽지 않는다.
 * 트랜잭션은 Facade 의 읽기 전용 트랜잭션이다.
 */
@Component
@RequiredArgsConstructor
public class SettlementPaymentFeeProcessor {

    private final SettlementItemRepositoryPort itemPort;
    private final SettlementMismatchRepositoryPort mismatchPort;
    private final SettlementDayRepositoryPort dayPort;
    private final PaymentSettlementProperties properties;

    /** 정산 수집 · 대사 기능이 켜져 있는가. 꺼져 있으면 운영에 정산 표가 아직 없을 수 있어 읽지 않는다(운영 DDL 은 켜기 전에 적용한다). */
    public boolean settlementEnabled() {
        return properties.enabled();
    }

    /**
     * 결제마다 수수료를 판정한다.
     *
     * @param paymentIds 요청한 결제 아이디(원문 — 중복 가능). 응답은 첫 등장 순서로 한 번씩이다
     * @param ledger 그 아이디로 읽은 결제 원장. 없는 아이디는 여기 없고 응답에서도 빠진다
     * @return 요청 순서(중복 제거)의 결제별 수수료
     */
    public List<SettlementPaymentFee> assess(Collection<Long> paymentIds, List<PaymentLedgerEntry> ledger) {
        Map<Long, PaymentLedgerEntry> byId = ledger.stream()
            .collect(Collectors.toMap(entry -> entry.payment().id(), Function.identity(), (first, second) -> first));
        List<PaymentLedgerEntry> found = new LinkedHashSet<>(paymentIds).stream().map(byId::get).filter(Objects::nonNull).toList();
        if (found.isEmpty()) {
            return List.of();
        }
        Set<String> paymentKeys = found.stream().map(entry -> entry.payment().paymentKey()).filter(Objects::nonNull)
            .collect(Collectors.toCollection(TreeSet::new));
        Map<String, List<PgSettlementItem>> itemsByKey = itemPort.findByPaymentKeys(paymentKeys).stream()
            .collect(Collectors.groupingBy(PgSettlementItem::paymentKey));
        Set<String> openMismatchKeys = mismatchPort.findByPaymentKeys(paymentKeys).stream()
            .filter(SettlementMismatch::isOpen)
            .map(SettlementMismatch::paymentKey)
            .collect(Collectors.toSet());
        Map<LocalDate, SettlementDayStatus> dayStatuses = dayStatuses(itemsByKey.values());

        return found.stream().map(entry -> {
            Payment payment = entry.payment();
            String paymentKey = payment.paymentKey();
            List<PgSettlementItem> items = paymentKey == null ? List.of() : itemsByKey.getOrDefault(paymentKey, List.of());
            return SettlementPaymentFee.assess(payment.id(), paymentKey, payment.amount().currency(), entry.cancelLedger().pgCanceled().amount(), items,
                dayStatuses, paymentKey != null && openMismatchKeys.contains(paymentKey), entry.pgCancelPending());
        }).toList();
    }

    /** 대사하는 통화(KRW) 거래의 매출일 상태. 대사하지 않는 통화(USD, #738)는 확정할 수 없어 읽지 않는다. 매출일이 없으면 질의하지 않는다. */
    private Map<LocalDate, SettlementDayStatus> dayStatuses(Collection<List<PgSettlementItem>> itemGroups) {
        Set<LocalDate> soldDates = itemGroups.stream().flatMap(List::stream)
            .filter(item -> item.currency() == SettlementReconciliation.CURRENCY)
            .map(PgSettlementItem::soldDate)
            .collect(Collectors.toCollection(TreeSet::new));
        if (soldDates.isEmpty()) {
            return Map.of();
        }
        return dayPort.findBySoldDates(soldDates, SettlementReconciliation.CURRENCY).stream()
            .collect(Collectors.toMap(SettlementDay::soldDate, SettlementDay::status, (first, second) -> first));
    }
}
