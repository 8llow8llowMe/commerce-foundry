package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery.Reference;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation.Decision;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation.Status;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.Cursor;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderLine;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderRow;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RecordedRefund;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RefundItem;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RestockState;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Approval;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.DecisionRow;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Line;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.OrderAmounts;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Refund;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.RefundLine;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.shared.commerce.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OrderContributionSourceProcessor {

    private static final Duration MAX_PERIOD = Duration.ofDays(31);
    private static final Instant MAX_AT = Instant.parse("9999-12-31T23:59:59.999999Z");
    /** 관측 한 번을 나눠 읽는 단위. 승인 목록은 승인 시각 인덱스가 없어 나눌 때마다 전체를 훑으므로 나누지 않는다. */
    private static final int OBSERVATION_CHUNK = 500;
    /** operations가 관측을 고정하는 증거 본문 상한 4MiB를 라인당 약 230바이트로 나눈 값보다 작게 둔다. */
    private static final int MAX_OBSERVED_LINES = 15_000;

    private final OrderContributionSourceQueryPort queryPort;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public OrderContributionSourceInfo read(OrderContributionSourceQuery query) {
        validate(query);
        List<Approval> candidates = queryPort.findApprovals(query, query.size() + 1);
        List<Approval> page = candidates.stream().limit(query.size()).toList();
        Cursor next = candidates.size() > query.size() ? cursor(page.getLast()) : null;
        return new OrderContributionSourceInfo(assembleOrders(page), next);
    }

    /** 한 트랜잭션에서만 고정된 주문 관측을 물질화한다. 각 호출의 결과는 독립 관측이다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public OrderContributionObservation observe(OrderContributionObservationQuery query) {
        var scope = new OrderContributionSourceQuery(query.from(), query.to(), query.currency(), OrderContributionSourceQuery.MAX_SIZE, null, null);
        validate(scope);
        Instant readStartedAt = clock.instant();
        var paymentIds = validateReferences(query, readStartedAt);

        // 전체 PAID 범위를 먼저 관측해 기대 목록 밖에서 발견된 행도 보존한다.
        var approvals = queryPort.findApprovals(scope, OrderContributionObservationQuery.MAX_APPROVALS + 1);
        if (approvals.size() > OrderContributionObservationQuery.MAX_APPROVALS) {
            throw invalidQuery();
        }
        var paidOrders = observeOrders(approvals);
        Map<Long, DecisionRow> decisions = new HashMap<>();
        for (var chunk : chunks(paymentIds)) {
            queryPort.findDecisions(chunk).forEach(row -> decisions.put(row.paymentId(), row));
        }
        var expectedDecisions = query.expectedApprovals().stream()
            .map(reference -> toDecision(reference, decisions.get(reference.paymentId()))).toList();
        return new OrderContributionObservation(query.from(), query.to(), query.currency(), readStartedAt, paidOrders, expectedDecisions);
    }

    private List<OrderRow> observeOrders(List<Approval> approvals) {
        List<OrderRow> orders = new ArrayList<>(approvals.size());
        int lines = 0;
        for (var chunk : chunks(approvals)) {
            var observed = assembleOrders(chunk);
            lines += observed.stream().mapToInt(order -> order.lines().size()).sum();
            if (lines > MAX_OBSERVED_LINES) {
                throw invalidQuery();
            }
            orders.addAll(observed);
        }
        return orders;
    }

    private static <T> List<List<T>> chunks(List<T> rows) {
        return IntStream.iterate(0, from -> from < rows.size(), from -> from + OBSERVATION_CHUNK)
            .mapToObj(from -> rows.subList(from, Math.min(from + OBSERVATION_CHUNK, rows.size()))).toList();
    }

    private static List<Long> validateReferences(OrderContributionObservationQuery query, Instant readStartedAt) {
        var references = query.expectedApprovals();
        if (query.to().isAfter(readStartedAt) || references.size() > OrderContributionObservationQuery.MAX_APPROVALS) {
            throw invalidQuery();
        }
        Set<Long> unique = new HashSet<>();
        List<Long> paymentIds = new ArrayList<>(references.size());
        for (var reference : references) {
            if (reference.orderId() <= 0 || reference.paymentId() <= 0 || !unique.add(reference.paymentId())
                || !validInstant(reference.approvedAt()) || reference.approvedAt().isBefore(query.from()) || !reference.approvedAt().isBefore(query.to())
                || reference.currency() == null || (query.currency() != null && reference.currency() != query.currency())) {
                throw invalidQuery();
            }
            paymentIds.add(reference.paymentId());
        }
        return paymentIds;
    }

    private static Decision toDecision(Reference reference, DecisionRow row) {
        if (row == null) {
            return new Decision(reference, Status.UNOBSERVED, null, null, false, null);
        }
        if (row.orderId() != reference.orderId() || row.currency() != reference.currency() || !reference.approvedAt().equals(row.approvedAt())) {
            return new Decision(reference, Status.REFERENCE_MISMATCH, null, null, false, null);
        }
        // 최초 거절은 저장된 주문 판정이다. 환불과 별도 복구의 종결은 여기서 판단하지 않는다.
        Status status = row.result() == OrderPayment.Result.PAID ? Status.APPLIED : Status.REJECTION_RECORDED;
        return new Decision(reference, status, row.id(), row.result(), row.restorationClaimId() != null, row.restoredAt());
    }

    private static Cursor cursor(Approval approval) {
        return new Cursor(approval.approvedAt(), approval.id());
    }

    private List<OrderRow> assembleOrders(List<Approval> page) {
        if (page.isEmpty()) {
            return List.of();
        }
        List<Long> orderIds = page.stream().map(Approval::orderId).toList();
        Map<Long, OrderAmounts> amounts = queryPort.findOrders(orderIds).stream().collect(Collectors.toMap(OrderAmounts::orderId, Function.identity()));
        Map<Long, List<Line>> lines = queryPort.findLines(orderIds).stream().collect(Collectors.groupingBy(Line::orderId));
        List<Refund> refundRows = queryPort.findRecordedRefunds(orderIds);
        Map<Long, List<Refund>> refunds = refundRows.stream().collect(Collectors.groupingBy(Refund::orderId));
        Map<Long, List<RefundLine>> refundLines = refundRows.isEmpty() ? Map.of()
            : queryPort.findRecordedRefundLines(orderIds).stream().collect(Collectors.groupingBy(RefundLine::claimId));
        return page.stream().map(approval -> toOrder(approval, amounts.get(approval.orderId()),
            lines.getOrDefault(approval.orderId(), List.of()), refunds.getOrDefault(approval.orderId(), List.of()), refundLines)).toList();
    }

    private static OrderRow toOrder(Approval approval, OrderAmounts amounts, List<Line> lines, List<Refund> refunds,
        Map<Long, List<RefundLine>> refundLines) {
        if (amounts == null || !Objects.equals(approval.paidOrderId(), approval.orderId()) || approval.amount() != amounts.totalAmount()
            || approval.currency() != amounts.currency() || approval.currency() != amounts.itemsCurrency()
            || approval.currency() != amounts.shippingFeeCurrency() || lines.isEmpty()) {
            throw inconsistent();
        }
        Map<Long, Integer> ordered = new HashMap<>();
        long remainingItemsAmount = amounts.itemsAmount();
        for (Line line : lines) {
            if (line.quantity() <= 0 || line.lineAmount() < 0 || line.lineAmount() > remainingItemsAmount || line.unitAmount() < 0
                || line.lineCurrency() != approval.currency() || line.unitCurrency() != approval.currency()
                || ordered.putIfAbsent(line.lineId(), line.quantity()) != null) {
                throw inconsistent();
            }
            remainingItemsAmount -= line.lineAmount();
        }
        if (remainingItemsAmount != 0) {
            throw inconsistent();
        }
        Map<Long, Long> refundedQuantities = new HashMap<>();
        List<RecordedRefund> recorded = new ArrayList<>();
        long remainingRefundable = approval.amount();
        for (Refund refund : refunds) {
            var record = toRefund(approval, refund, refundLines.getOrDefault(refund.claimId(), List.of()), ordered, refundedQuantities);
            if (refund.amount() > remainingRefundable) {
                throw inconsistent();
            }
            remainingRefundable -= refund.amount();
            if (record.returnDeduction() != null) {
                if (record.returnDeduction().amount() > remainingRefundable) {
                    throw inconsistent();
                }
                remainingRefundable -= record.returnDeduction().amount();
            }
            recorded.add(record);
        }
        var currency = approval.currency();
        var orderLines = lines.stream().map(line -> new OrderLine(line.lineId(), line.productId(), line.skuId(), line.quantity(),
            Money.of(line.unitAmount(), currency), Money.of(line.lineAmount(), currency))).toList();
        return new OrderRow(approval.orderId(), approval.paymentId(), approval.approvedAt(), Money.of(amounts.itemsAmount(), currency),
            Money.of(amounts.shippingFeeAmount(), currency), Money.of(amounts.totalAmount(), currency), orderLines, List.copyOf(recorded));
    }

    private static RecordedRefund toRefund(Approval approval, Refund refund, List<RefundLine> lines, Map<Long, Integer> ordered,
        Map<Long, Long> refundedQuantities) {
        if (!Objects.equals(refund.paymentId(), approval.paymentId()) || refund.currency() != approval.currency()
            || refund.amount() == null || refund.amount() < 0 || lines.isEmpty()) {
            throw inconsistent();
        }
        Set<Long> seen = new HashSet<>();
        for (RefundLine line : lines) {
            Integer orderedQuantity = ordered.get(line.lineId());
            if (orderedQuantity == null || line.quantity() <= 0 || !seen.add(line.lineId())
                || refundedQuantities.merge(line.lineId(), (long) line.quantity(), Long::sum) > orderedQuantity) {
                throw inconsistent();
            }
        }
        RestockState state = restockState(refund);
        Integer restocked = state == RestockState.NOT_REQUESTED ? 0 : null;
        var refundItems = lines.stream().map(line -> new RefundItem(line.lineId(), line.quantity(), restocked)).toList();
        Money deduction = state == RestockState.NOT_APPLICABLE ? null : Money.of(refund.deduction(), refund.currency());
        return new RecordedRefund(refund.claimId(), refund.type(), Money.of(refund.amount(), refund.currency()), deduction, state, refundItems);
    }

    private static RestockState restockState(Refund refund) {
        if (refund.type() == Claim.Type.CANCELLATION) {
            return RestockState.NOT_APPLICABLE;
        }
        if (refund.restockRequested() == null || refund.deduction() == null || refund.deduction() < 0) {
            throw inconsistent();
        }
        return refund.restockRequested() ? RestockState.UNKNOWN : RestockState.NOT_REQUESTED;
    }

    private static void validate(OrderContributionSourceQuery query) {
        if (!validInstant(query.from()) || !validInstant(query.to()) || !query.from().isBefore(query.to())
            || Duration.between(query.from(), query.to()).compareTo(MAX_PERIOD) > 0
            || query.size() < 1 || query.size() > OrderContributionSourceQuery.MAX_SIZE
            || (query.afterApprovedAt() == null) != (query.afterApprovalId() == null)) {
            throw invalidQuery();
        }
        Instant after = query.afterApprovedAt();
        if (after != null && (!validInstant(after) || after.isBefore(query.from()) || !after.isBefore(query.to()) || query.afterApprovalId() <= 0)) {
            throw invalidQuery();
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && !value.isAfter(MAX_AT) && value.getNano() % 1000 == 0;
    }

    private static OrderException invalidQuery() {
        return new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_QUERY_INVALID);
    }

    private static OrderException inconsistent() {
        return new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_INCONSISTENT);
    }
}
