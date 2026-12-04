package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.Cursor;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderLine;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderRow;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RecordedRefund;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RefundItem;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RestockState;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Approval;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Line;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.OrderAmounts;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Refund;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.RefundLine;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.shared.commerce.Money;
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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OrderContributionSourceProcessor {

    private static final Duration MAX_PERIOD = Duration.ofDays(31);
    private static final Instant MAX_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

    private final OrderContributionSourceQueryPort queryPort;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public OrderContributionSourceInfo read(OrderContributionSourceQuery query) {
        validate(query);
        List<Approval> candidates = queryPort.findApprovals(query, query.size() + 1);
        List<Approval> page = candidates.stream().limit(query.size()).toList();
        if (page.isEmpty()) {
            return new OrderContributionSourceInfo(List.of(), null);
        }
        List<Long> orderIds = page.stream().map(Approval::orderId).toList();
        Map<Long, OrderAmounts> amounts = queryPort.findOrders(orderIds).stream().collect(Collectors.toMap(OrderAmounts::orderId, Function.identity()));
        Map<Long, List<Line>> lines = queryPort.findLines(orderIds).stream().collect(Collectors.groupingBy(Line::orderId));
        List<Refund> refundRows = queryPort.findRecordedRefunds(orderIds);
        Map<Long, List<Refund>> refunds = refundRows.stream().collect(Collectors.groupingBy(Refund::orderId));
        Map<Long, List<RefundLine>> refundLines = refundRows.isEmpty() ? Map.of()
            : queryPort.findRecordedRefundLines(orderIds).stream().collect(Collectors.groupingBy(RefundLine::claimId));
        List<OrderRow> orders = page.stream().map(approval -> toOrder(approval, amounts.get(approval.orderId()),
            lines.getOrDefault(approval.orderId(), List.of()), refunds.getOrDefault(approval.orderId(), List.of()), refundLines)).toList();
        Approval last = page.getLast();
        Cursor next = candidates.size() > query.size() ? new Cursor(last.approvedAt(), last.id()) : null;
        return new OrderContributionSourceInfo(orders, next);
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
            throw new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_QUERY_INVALID);
        }
        Instant after = query.afterApprovedAt();
        if (after != null && (!validInstant(after) || after.isBefore(query.from()) || !after.isBefore(query.to()) || query.afterApprovalId() <= 0)) {
            throw new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_QUERY_INVALID);
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && !value.isAfter(MAX_AT) && value.getNano() % 1000 == 0;
    }

    private static OrderException inconsistent() {
        return new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_INCONSISTENT);
    }
}
