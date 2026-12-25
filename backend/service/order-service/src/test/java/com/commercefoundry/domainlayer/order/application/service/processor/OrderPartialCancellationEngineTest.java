package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.autoConfirmation;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.presenter.OrderPartialCancellationWebPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;
import com.commercefoundry.domainlayer.order.application.exception.ClaimRequestKeyConflictException;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationQuoteInfo;
import com.commercefoundry.domainlayer.order.application.port.in.OrderPartialCancellationWebUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.StockRestorationPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentQueryResult;
import com.commercefoundry.domainlayer.order.application.service.OrderPartialCancellationWebFacade;
import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimAdminRecoveryPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.ClaimRecoverySituation;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuote;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusTransitionException;
import com.commercefoundry.domainlayer.order.domain.model.StatusChangedBy;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/**
 * 결제 후 고객 부분 취소 접수 (#684 PR-4a) — 실제 Facade · 접수 Processor · 취소 엔진(Processor · 파이프라인)에 가짜 저장소 · 원격을 붙여, 접수 판정의 오류 분기
 * (047~051 · 056 · 020 · 035 · 055 · 033 · 025) · 같은 키 재생 · 접수 뒤 엔진 진행(결제 완료 복귀 · 연속 부분 취소 · 마지막 수량의 취소 완료) · 막힘(016) ·
 * 정리 불가 경보를 잇는다. PR-4b 는 미리보기(같은 판정 · 미리보기 금액 = 접수 금액, Presenter 응답까지)와 결제 검토 LOW-1(판정 · 결제수단 확인의 020 · 055 · 056
 * 뒤 재생)을 더했다. 값은 모두 가짜다.
 *
 * <p>주문: A 40,000 × 1(SKU 9001, 항목 101) · B 10,000 × 2(SKU 9002, 항목 102), 5만 원 이상 무료배송(기본 배송비 3,000), 결제 60,000.
 * A 부분 취소는 남은 B 20,000 이 기준 아래라 배송비 3,000 을 다시 받아 37,000, 이어서 B × 1 은 10,000, 마지막 B × 1 은 10,000 + 배송비 환불 3,000 = 13,000 이다.
 */
class OrderPartialCancellationEngineTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final long ORDER = 1L;
    private static final long MEMBER = 7L;
    private static final long PAYMENT = 77L;
    private static final long RESERVATION = 99L;
    private static final long ITEM_A = 101L;
    private static final long ITEM_B = 102L;
    private static final OrderQuote QUOTE = domesticQuote(quoteLine(9001, 40_000, 1), quoteLine(9002, 10_000, 2));

    private final List<String> events = new ArrayList<>();
    private final InMemoryClaims claims = new InMemoryClaims(events);
    private final Map<Long, Order> orderRows = new HashMap<>();
    private final List<OrderStatusHistory> histories = new ArrayList<>();
    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final OrderPaymentRepositoryPort payments = mock(OrderPaymentRepositoryPort.class);
    private final Deque<PaymentCancelQueryResult> paymentAnswers = new ArrayDeque<>();
    private final List<String> paymentCalls = new ArrayList<>();
    private final List<String> restorations = new ArrayList<>();
    private final SnowflakeIdGenerator ids = new SnowflakeIdGenerator(6, 6);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private OrderCancellationProperties properties = properties(true, true);
    private OrderQuote quote = QUOTE;
    /** payment 결제 조회의 답 — 기본은 승인 · 부분 취소 가능. */
    private PaymentQueryPort paymentQueryPort = paymentId -> {
        events.add("query payment");
        return Optional.of(payment(PaymentQueryResult.DONE, true));
    };
    /** 주문 NOWAIT 잠금(접수 tx1 · 환불 반영 tx2) 직전에 끼워 넣을 동작 — 다른 TX 의 커밋 · 잠금 경합을 흉내 낸다. */
    private Runnable onMemberOrderLock = () -> { };
    /** 잠그지 않는 본인 주문 읽기(판정 · 재생 판정 · 결과) 직전에 끼워 넣을 동작 — 판정 사이에 끼어드는 같은 키 요청의 커밋을 흉내 낸다(LOW-1). */
    private Runnable onMemberOrderRead = () -> { };
    private Runnable onOrderLock = () -> { };
    private OrderCancellationPipelineProcessor pipeline;

    @BeforeEach
    void wire() {
        when(orders.findById(anyLong())).thenAnswer(call -> Optional.ofNullable(orderRows.get(call.<Long>getArgument(0))));
        when(orders.findByIdAndMemberId(anyLong(), anyLong())).thenAnswer(call -> {
            events.add("read order");
            onMemberOrderRead.run();
            long memberId = call.getArgument(1);
            return Optional.ofNullable(orderRows.get(call.<Long>getArgument(0))).filter(order -> order.memberId() == memberId);
        });
        when(orders.findByIdAndMemberIdForUpdate(anyLong(), anyLong())).thenAnswer(call -> {
            events.add("lock order");
            onMemberOrderLock.run();
            long memberId = call.getArgument(1);
            return Optional.ofNullable(orderRows.get(call.<Long>getArgument(0))).filter(order -> order.memberId() == memberId);
        });
        when(orders.findByIdForUpdate(anyLong())).thenAnswer(call -> {
            events.add("lock order for refund");
            onOrderLock.run();
            return Optional.ofNullable(orderRows.get(call.<Long>getArgument(0)));
        });
        doAnswer(call -> {
            Order changed = call.getArgument(0);
            Order current = orderRows.get(changed.id());
            if (!Objects.equals(current.version(), changed.version())) {
                throw new ObjectOptimisticLockingFailureException("OrderEntity", changed.id());
            }
            orderRows.put(changed.id(), with(changed, changed.status(), changed.version() + 1));
            histories.add(call.getArgument(1));
            events.add("save order " + changed.status());
            return null;
        }).when(orders).saveStatusChange(any(), any());
        when(payments.findPaidByOrderId(ORDER)).thenAnswer(call -> Optional.of(
            OrderPayment.paid(5L, order(OrderStatus.PAID), PAYMENT, quote.totalAmount(), NOW, UUID.nameUUIDFromBytes("event".getBytes(StandardCharsets.UTF_8)))));
        PaymentCancelPort paymentCancelPort = new PaymentCancelPort() {
            @Override
            public PaymentCancelQueryResult cancel(long paymentId, long claimId, Money amount) {
                paymentCalls.add(paymentId + ":" + amount.amount() + " " + amount.currency());
                return paymentAnswers.isEmpty() ? PaymentCancelQueryResult.succeeded() : paymentAnswers.poll();
            }

            @Override
            public PaymentCancelVoidQueryResult confirmNoRefund(long paymentId, long orderId, long claimId, Money amount) {
                throw new AssertionError("부분 취소 접수 · 엔진은 무환불 판정을 부르지 않는다");
            }

            @Override
            public PaymentExternalRefundQueryResult recordExternalRefund(
                long paymentId, long orderId, long claimId, Money amount, ManualRefundChannel channel, UnreconciledRefundEvidence evidence
            ) {
                throw new AssertionError("부분 취소 접수 · 엔진은 외부 확인 환불 기록을 부르지 않는다");
            }

            @Override
            public PaymentManualNoRefundQueryResult confirmNoRefundManually(
                long paymentId, long orderId, long claimId, Money amount, long actorId, ManualNoRefundSource source, String memo
            ) {
                throw new AssertionError("부분 취소 접수 · 엔진은 수동 무환불 봉인을 부르지 않는다");
            }
        };
        StockRestorationPort stockRestorationPort = new StockRestorationPort() {
            @Override
            public void restoreCancellation(long claimId, long reservationId, SortedMap<Long, Integer> quantitiesBySkuId) {
                restorations.add(reservationId + ":" + quantitiesBySkuId);
            }

            @Override
            public void restoreReturn(long claimId, long reservationId, SortedMap<Long, Integer> quantitiesBySkuId) {
                throw new AssertionError("취소 클레임은 반품 복원을 부르지 않는다");
            }
        };
        OrderCancellationProcessor cancellationProcessor = new OrderCancellationProcessor(orders, claims, payments, properties(true, true), ids, clock,
            autoConfirmation());
        pipeline = new OrderCancellationPipelineProcessor(cancellationProcessor, paymentCancelPort, stockRestorationPort,
            partial -> events.add("unsettled " + (partial ? "partial" : "full")));
        givenOrder(OrderStatus.PAID);
    }

    private OrderPartialCancellationWebFacade facade() {
        OrderPartialCancellationProcessor processor = new OrderPartialCancellationProcessor(orders, claims, payments, id -> paymentQueryPort.findPayment(id),
            properties, ids, clock);
        return new OrderPartialCancellationWebFacade(processor, pipeline, new OrderPartialCancellationWebPresenter());
    }

    private OrderPartialCancellationInfo cancel(UUID key, Long expectedRefund, OrderPartialCancellationCommand.Item... items) {
        return facade().requestPartialCancellation(command(key, expectedRefund, items));
    }

    private static OrderPartialCancellationCommand command(UUID key, Long expectedRefund, OrderPartialCancellationCommand.Item... items) {
        return new OrderPartialCancellationCommand(MEMBER, ORDER, key, OrderCancelReason.OTHER, List.of(items), expectedRefund == null ? null : krw(expectedRefund));
    }

    private OrderPartialCancellationQuoteInfo quote(OrderPartialCancellationCommand.Item... items) {
        return facade().quotePartialCancellation(new OrderPartialCancellationQuoteCommand(MEMBER, ORDER, List.of(items)));
    }

    private static OrderPartialCancellationCommand.Item item(long orderItemId, int quantity) {
        return new OrderPartialCancellationCommand.Item(orderItemId, quantity);
    }

    // ---- 정상 접수 → 엔진 진행 ----

    @Test
    @DisplayName("부분 취소 접수 → 환불 → 결제 완료 복귀(남은 수량 출고) → 그 클레임 수량만 복원. 결제 조회는 주문 잠금 전 트랜잭션 밖이다")
    void acceptedPartialCancellationReturnsOrderToPaid() {
        OrderPartialCancellationInfo info = cancel(UUID.randomUUID(), 37_000L, item(ITEM_A, 1));

        assertThat(info.created()).isTrue();
        assertThat(info.orderStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(info.claim().status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(info.claim().expectedRefund()).isEqualTo(krw(37_000));
        assertThat(info.refund()).extracting(CancellationRefundPolicy.RefundBreakdown::itemsAmount, CancellationRefundPolicy.RefundBreakdown::shippingFeeRefund,
            CancellationRefundPolicy.RefundBreakdown::shippingFeeRecharge, CancellationRefundPolicy.RefundBreakdown::amount).containsExactly(40_000L, 0L, 3_000L, 37_000L);
        assertThat(paymentCalls).containsExactly(PAYMENT + ":37000 KRW");
        assertThat(restorations).containsExactly(RESERVATION + ":{9001=1}");
        assertThat(histories).extracting(OrderStatusHistory::fromStatus, OrderStatusHistory::toStatus, OrderStatusHistory::changedByType,
            OrderStatusHistory::reason).containsExactly(
            org.assertj.core.groups.Tuple.tuple(OrderStatus.PAID, OrderStatus.CANCEL_REQUESTED, StatusChangedBy.CUSTOMER, "OTHER"),
            org.assertj.core.groups.Tuple.tuple(OrderStatus.CANCEL_REQUESTED, OrderStatus.PAID, StatusChangedBy.SERVICE,
                OrderStatusHistory.PARTIAL_CANCELLATION_REFUNDED));
        assertThat(events).containsSubsequence("read order", "query payment", "lock order", "save order CANCEL_REQUESTED", "insert claim",
            "lock order for refund", "update claim REFUNDED", "save order PAID");
        assertThat(events.indexOf("query payment")).isLessThan(events.indexOf("lock order"));
    }

    @Test
    @DisplayName("부분 취소 세 번(A · B · 마지막 B) — 환불 합 = 결제 총액, 마지막 남은 수량의 부분 취소로 주문이 취소 완료다. 두 번째부터는 부분 취소된 결제다")
    void sequentialPartialCancellationsSumToTotalAndLastOneCancelsOrder() {
        OrderPartialCancellationInfo first = cancel(UUID.randomUUID(), null, item(ITEM_A, 1));
        paymentQueryPort = paymentId -> Optional.of(payment("PARTIAL_CANCELED", true));
        OrderPartialCancellationInfo second = cancel(UUID.randomUUID(), 10_000L, item(ITEM_B, 1));
        OrderPartialCancellationInfo last = cancel(UUID.randomUUID(), 13_000L, item(ITEM_B, 1));

        assertThat(List.of(first, second, last)).extracting(info -> info.claim().expectedRefund().amount()).containsExactly(37_000L, 10_000L, 13_000L);
        assertThat(first.refund().amount() + second.refund().amount() + last.refund().amount()).isEqualTo(quote.totalAmount().amount());
        assertThat(last.refund()).extracting(CancellationRefundPolicy.RefundBreakdown::itemsAmount, CancellationRefundPolicy.RefundBreakdown::shippingFeeRefund,
            CancellationRefundPolicy.RefundBreakdown::shippingFeeRecharge).containsExactly(10_000L, 3_000L, 0L);
        assertThat(List.of(first, second)).extracting(OrderPartialCancellationInfo::orderStatus).containsOnly(OrderStatus.PAID);
        assertThat(last.orderStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(histories.getLast()).extracting(OrderStatusHistory::toStatus, OrderStatusHistory::reason)
            .containsExactly(OrderStatus.CANCELED, OrderStatusHistory.CANCELLATION_REFUNDED);
        assertThat(restorations).containsExactly(RESERVATION + ":{9001=1}", RESERVATION + ":{9002=1}", RESERVATION + ":{9002=1}");
        assertThat(paymentCalls).hasSize(3);
    }

    // ---- 같은 키 재생 ----

    @Test
    @DisplayName("같은 키 · 같은 본문(항목 순서 무관)은 원격 · 쓰기 없이 같은 클레임을 돌려준다 — 주문이 바뀌고 게이트가 닫힌 뒤에도 된다")
    void sameKeySameBodyReplays() {
        UUID key = UUID.randomUUID();
        OrderPartialCancellationInfo created = facade().requestPartialCancellation(
            new OrderPartialCancellationCommand(MEMBER, ORDER, key, OrderCancelReason.OTHER, List.of(item(ITEM_B, 1), item(ITEM_A, 1)), null));
        int historyCount = histories.size();
        events.clear();
        properties = properties(false, false);

        OrderPartialCancellationInfo replay = facade().requestPartialCancellation(
            new OrderPartialCancellationCommand(MEMBER, ORDER, key, OrderCancelReason.OTHER, List.of(item(ITEM_A, 1), item(ITEM_B, 1)), krw(47_000)));

        assertThat(created.created()).isTrue();
        assertThat(replay.created()).isFalse();
        assertThat(replay.claim().id()).isEqualTo(created.claim().id());
        assertThat(replay.refund()).isEqualTo(created.refund());
        assertThat(paymentCalls).hasSize(1);
        assertThat(histories).hasSize(historyCount);
        assertThat(events).doesNotContain("query payment", "lock order", "insert claim");
    }

    @Test
    @DisplayName("같은 키 · 다른 본문(항목 · 수량 · 사유 · 예상 환불액)과 예약 키(결정적 전체 취소 키)는 409 ORDER_049 다")
    void reusedOrReservedKeyIs049() {
        UUID key = UUID.randomUUID();
        cancel(key, null, item(ITEM_A, 1));
        events.clear();

        assertCode(() -> cancel(key, null, item(ITEM_B, 1)), OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        assertCode(() -> cancel(key, 36_999L, item(ITEM_A, 1)), OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        assertCode(() -> facade().requestPartialCancellation(new OrderPartialCancellationCommand(MEMBER, ORDER, key, OrderCancelReason.CHANGE_OF_MIND,
            List.of(item(ITEM_A, 1)), null)), OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        assertCode(() -> cancel(Claim.cancellationRequestKey(ORDER), null, item(ITEM_B, 1)), OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        assertThat(events).doesNotContain("query payment", "insert claim");
    }

    // ---- 접수 판정의 오류 분기 ----

    @Test
    @DisplayName("항목 무효(없음 · 주문에 없는 항목 · 0 · 음수 · 중복)는 400 ORDER_047 이고 아무것도 쓰지 않는다")
    void invalidItemsAre047() {
        List<List<OrderPartialCancellationCommand.Item>> invalid = List.of(List.of(), List.of(item(999L, 1)), List.of(item(ITEM_A, 0)), List.of(item(ITEM_B, -1)),
            List.of(item(ITEM_B, 1), item(ITEM_B, 1)));
        for (List<OrderPartialCancellationCommand.Item> items : invalid) {
            assertCode(() -> facade().requestPartialCancellation(new OrderPartialCancellationCommand(MEMBER, ORDER, UUID.randomUUID(), OrderCancelReason.OTHER,
                items, null)), OrderErrorCode.PARTIAL_CANCELLATION_ITEM_INVALID);
        }
        assertNothingWritten();
    }

    @Test
    @DisplayName("이미 취소에 잡힌 수량 + 이번 수량 > 주문 수량이면 409 ORDER_048 — 정산된 부분 취소도 센다")
    void cumulativeQuantityOverOrderIs048() {
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 2)), OrderErrorCode.PARTIAL_CANCELLATION_QUANTITY_EXCEEDED);
        cancel(UUID.randomUUID(), null, item(ITEM_B, 1));
        int claimCount = claims.rows.size();

        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 2)), OrderErrorCode.PARTIAL_CANCELLATION_QUANTITY_EXCEEDED);
        assertThat(claims.rows).hasSize(claimCount);
        assertThat(orderRows.get(ORDER).status()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    @DisplayName("다시 받는 배송비가 취소 금액 이상이라 환불액이 0 이하면 409 ORDER_050 이다(사용자 결정 Q2)")
    void nonPayableRefundIs050() {
        // A 48,000 · B 2,000 = 50,000 무료배송 — B 만 취소하면 48,000 이 기준 아래라 3,000 재부과, 환불 2,000 − 3,000 < 0
        quote = domesticQuote(quoteLine(9001, 48_000, 1), quoteLine(9002, 2_000, 1));
        givenOrder(OrderStatus.PAID);

        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 1)), OrderErrorCode.PARTIAL_CANCELLATION_REFUND_NOT_PAYABLE);
        assertNothingWritten();
    }

    @Test
    @DisplayName("예상 환불액이 다시 계산한 값과 다르면 409 ORDER_051 이다")
    void expectedRefundMismatchIs051() {
        assertCode(() -> cancel(UUID.randomUUID(), 40_000L, item(ITEM_A, 1)), OrderErrorCode.PARTIAL_CANCELLATION_REFUND_CHANGED);
        assertNothingWritten();
    }

    @Test
    @DisplayName("예상 환불액의 금액은 같고 통화만 주문 통화와 다르면 409 ORDER_051 이다")
    void expectedRefundCurrencyMismatchIs051() {
        assertCode(() -> facade().requestPartialCancellation(new OrderPartialCancellationCommand(MEMBER, ORDER, UUID.randomUUID(), OrderCancelReason.OTHER,
            List.of(item(ITEM_A, 1)), Money.of(37_000, CurrencyCode.USD))), OrderErrorCode.PARTIAL_CANCELLATION_REFUND_CHANGED);
        assertNothingWritten();
    }

    @Test
    @DisplayName("같은 키 · 같은 항목에 예상 환불액의 통화만 다르면 재생이 아니라 409 ORDER_049 다")
    void sameKeyWithOtherCurrencyIs049() {
        UUID key = UUID.randomUUID();
        cancel(key, 37_000L, item(ITEM_A, 1));

        assertCode(() -> facade().requestPartialCancellation(new OrderPartialCancellationCommand(MEMBER, ORDER, key, OrderCancelReason.OTHER,
            List.of(item(ITEM_A, 1)), Money.of(37_000, CurrencyCode.USD))), OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
    }

    @Test
    @DisplayName("부분 취소 불가 결제수단(false) · 모름(null) · 승인 · 부분 취소가 아닌 결제는 409 ORDER_056 이고 주문을 잠그지 않는다")
    void paymentMethodWithoutPartialCancellationIs056() {
        for (PaymentQueryResult answer : List.of(payment(PaymentQueryResult.DONE, false), payment(PaymentQueryResult.DONE, null),
            payment("CANCELED", true), payment("WAITING_FOR_DEPOSIT", true))) {
            paymentQueryPort = paymentId -> Optional.of(answer);
            assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.PARTIAL_CANCELLATION_NOT_SUPPORTED);
        }
        assertThat(events).doesNotContain("lock order");
        assertNothingWritten();
    }

    @Test
    @DisplayName("결제 조회 실패는 503 ORDER_035(다시 시도), 결제가 없거나 다른 주문의 결제면 500 ORDER_033 이다")
    void paymentQueryFailures() {
        paymentQueryPort = paymentId -> {
            throw new PaymentQueryException(PaymentQueryException.Failure.UNAVAILABLE);
        };
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.CANCELLATION_UNAVAILABLE);
        paymentQueryPort = paymentId -> Optional.empty();
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.CANCELLATION_PAYMENT_MISSING);
        paymentQueryPort = paymentId -> Optional.of(new PaymentQueryResult(PAYMENT, ORDER + 1, MEMBER, PaymentQueryResult.DONE, krw(60_000), NOW, "카드", true));
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.CANCELLATION_PAYMENT_MISSING);
        assertNothingWritten();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = "PAID", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("결제 완료가 아닌 주문(제작 중 · 상품 준비중 · 취소 요청 등)은 409 ORDER_020 이다(사용자 결정 Q1)")
    void nonPaidOrderIs020(OrderStatus status) {
        givenOrder(status);

        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID);
        assertThat(events).doesNotContain("query payment");
    }

    @Test
    @DisplayName("부분 취소 플래그 · 결제 후 취소 재시도 게이트 중 하나라도 닫혀 있으면 503 ORDER_035 다")
    void closedGatesAre035() {
        for (OrderCancellationProperties closed : List.of(properties(false, true), properties(true, false))) {
            properties = closed;
            assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.CANCELLATION_UNAVAILABLE);
        }
        assertNothingWritten();
    }

    @Test
    @DisplayName("운영자가 거절한 전체 취소가 있는 주문은 409 ORDER_055 다(고객 cancelable=false 와 같은 판정), 남의 주문은 404 ORDER_001")
    void rejectedFullCancellationIs055AndOthersOrderIs001() {
        claims.put(new Claim(900L, ORDER, Claim.cancellationRequestKey(ORDER), Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(60_000), PAYMENT, 0, null,
            null, List.of(new ClaimItem(901L, ITEM_A, 1, ClaimItem.Reason.OTHER)), NOW, 2L), 2L);

        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 1)), OrderErrorCode.CANCELLATION_ALREADY_REJECTED);
        assertCode(() -> facade().requestPartialCancellation(new OrderPartialCancellationCommand(MEMBER + 1, ORDER, UUID.randomUUID(), OrderCancelReason.OTHER,
            List.of(item(ITEM_B, 1)), null)), OrderErrorCode.NOT_FOUND_ORDER);
    }

    // ---- 동시성 · 진 쪽 ----

    @Test
    @DisplayName("접수 tx1 의 주문 NOWAIT 잠금에서 지면 — 같은 키 · 같은 본문이 먼저 접수했으면 재생, 아니면 409 ORDER_025 이고 결제 취소를 부르지 않는다")
    void lostOrderLockReplaysOrConflicts() {
        onMemberOrderLock = () -> {
            throw new CannotAcquireLockException("nowait");
        };
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_A, 1)), OrderErrorCode.ORDER_CONCURRENTLY_CHANGED);

        UUID key = UUID.randomUUID();
        Claim winner = Claim.requestPartialCancellation(800L, orderRows.get(ORDER), key, Map.of(), Map.of(ITEM_A, 1), PAYMENT, OrderCancelReason.OTHER,
            new AtomicLong(8_000)::incrementAndGet, NOW, LEASE);
        onMemberOrderLock = () -> {
            claims.put(winner, 0L);
            throw new CannotAcquireLockException("nowait");
        };
        OrderPartialCancellationInfo replay = cancel(key, 37_000L, item(ITEM_A, 1));

        assertThat(replay.created()).isFalse();
        assertThat(replay.claim().id()).isEqualTo(800L);
        assertThat(paymentCalls).isEmpty();
    }

    @Test
    @DisplayName("주문당 열린 취소 하나 — 부분 취소 접수 뒤(환불 미확정) 다른 키의 부분 취소는 주문이 취소 요청이라 409 ORDER_020, 결제 취소는 한 번이다")
    void secondPartialWhileFirstIsOpenIs020() {
        paymentAnswers.add(PaymentCancelQueryResult.unknown());
        OrderPartialCancellationInfo first = cancel(UUID.randomUUID(), null, item(ITEM_A, 1));

        assertThat(first.orderStatus()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(first.claim().status()).isEqualTo(Claim.Status.REQUESTED);
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 1)), OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID);
        assertThat(paymentCalls).hasSize(1);
        assertThat(claims.rows).hasSize(1);
    }

    // ---- PR-4 머지 조건 ① · ② ----

    @Test
    @DisplayName("머지 조건 ① — 부분 취소 환불이 016(겹침)이면 막힘이다: 주문은 취소 요청, 처리 상황은 다른 환불 대기, 기한 안 수동 확정 후보가 아니고 취소 거절(A4) 후보다")
    void blockedRefundIsWaitingNotRejected() {
        paymentAnswers.add(PaymentCancelQueryResult.rejected(Claim.REFUND_BLOCKED_CODE));

        OrderPartialCancellationInfo info = cancel(UUID.randomUUID(), null, item(ITEM_A, 1));

        assertThat(info.orderStatus()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(info.claim().status()).isEqualTo(Claim.Status.REFUND_FAILED);
        assertThat(info.claim().isRefundWaiting()).isTrue();
        assertThat(info.claim().isRefundRejected()).isFalse();
        assertThat(ClaimRecoverySituation.of(info.claim())).isEqualTo(ClaimRecoverySituation.REFUND_WAITING);
        assertThat(ClaimAdminRecoveryPolicy.isRefundConfirmationCandidate(info.claim(), false)).isFalse();
        assertThat(ClaimAdminRecoveryPolicy.isCancellationRejectionCandidate(info.claim())).isTrue();
        assertThat(restorations).isEmpty();
    }

    @Test
    @DisplayName("머지 조건 ② — 환불 뒤 주문을 정리할 수 없으면(데이터 이상) 클레임 RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED) · 복원 없음 · 부분 취소 정리 불가 지표")
    void unsettledPartialCancellationIsAlerted() {
        // 환불 반영(tx2)이 주문을 잠그기 직전에 주문이 취소 요청이 아니게 바뀐 데이터 이상을 흉내 낸다
        onOrderLock = () -> orderRows.put(ORDER, with(orderRows.get(ORDER), OrderStatus.PREPARING, orderRows.get(ORDER).version() + 1));

        OrderPartialCancellationInfo info = cancel(UUID.randomUUID(), null, item(ITEM_A, 1));

        assertThat(info.claim().status()).isEqualTo(Claim.Status.RESTORATION_FAILED);
        assertThat(info.claim().failureCode()).isEqualTo(OrderCancellationProcessor.ORDER_STATUS_UNEXPECTED);
        assertThat(events).contains("unsettled partial");
        assertThat(restorations).isEmpty();
    }

    // ---- PR-4b 미리보기 = 접수 금액 ----

    @Test
    @DisplayName("미리보기 — 쓰지 않고(잠금 · 클레임 · 이력 · 결제 취소 없음) 접수와 같은 내역을 낸다. 그 금액을 예상 환불액으로 보낸 접수는 051 없이 같은 내역이다(세 번 연속)")
    void quoteMatchesIntakeAmount() {
        OrderPartialCancellationQuoteInfo first = quote(item(ITEM_A, 1));

        assertThat(first.refund()).extracting(CancellationRefundPolicy.RefundBreakdown::itemsAmount, CancellationRefundPolicy.RefundBreakdown::shippingFeeRefund,
            CancellationRefundPolicy.RefundBreakdown::shippingFeeRecharge, CancellationRefundPolicy.RefundBreakdown::amount).containsExactly(40_000L, 0L, 3_000L, 37_000L);
        assertThat(first.quantities()).isEqualTo(Map.of(ITEM_A, 1));
        assertThat(events).contains("query payment").doesNotContain("lock order");
        assertNothingWritten();

        OrderPartialCancellationInfo accepted = cancel(UUID.randomUUID(), first.refund().amount(), item(ITEM_A, 1));
        assertThat(accepted.created()).isTrue();
        assertThat(accepted.refund()).isEqualTo(first.refund());

        paymentQueryPort = paymentId -> Optional.of(payment("PARTIAL_CANCELED", true));
        List<Long> amounts = new ArrayList<>(List.of(first.refund().amount()));
        for (int round = 0; round < 2; round++) {
            OrderPartialCancellationQuoteInfo next = quote(item(ITEM_B, 1));
            OrderPartialCancellationInfo done = cancel(UUID.randomUUID(), next.refund().amount(), item(ITEM_B, 1));
            assertThat(done.refund()).isEqualTo(next.refund());
            assertThat(done.claim().expectedRefund()).isEqualTo(krw(next.refund().amount()));
            amounts.add(next.refund().amount());
        }
        assertThat(amounts).containsExactly(37_000L, 10_000L, 13_000L);
        assertThat(orderRows.get(ORDER).status()).isEqualTo(OrderStatus.CANCELED);
    }

    @Test
    @DisplayName("미리보기 응답(Presenter)의 refund.refundAmount 를 접수 본문 예상 환불액으로 보내면 접수 응답의 refund 와 같다 — 항목은 아이디 오름차순")
    void quoteResponseAmountIsAcceptedByIntakeResponse() {
        OrderPartialCancellationQuoteResponse quoted = facade().quote(new OrderPartialCancellationQuoteCommand(MEMBER, ORDER,
            List.of(item(ITEM_B, 1), item(ITEM_A, 1))));
        Money expected = krw(quoted.refund().refundAmount().amount());

        OrderPartialCancellationWebUseCase.Result result = facade().request(new OrderPartialCancellationCommand(MEMBER, ORDER, UUID.randomUUID(),
            OrderCancelReason.CHANGE_OF_MIND, List.of(item(ITEM_A, 1), item(ITEM_B, 1)), expected));

        assertThat(quoted.items()).extracting(OrderPartialCancellationQuoteResponse.Item::orderItemId).containsExactly(String.valueOf(ITEM_A), String.valueOf(ITEM_B));
        assertThat(quoted.refund().refundAmount()).isEqualTo(MoneyItem.of(47_000L, "KRW"));
        assertThat(result.created()).isTrue();
        assertThat(result.cancellation().refund()).isEqualTo(quoted.refund());
        assertThat(result.cancellation().orderStatus().code()).isEqualTo("PAID");
        assertThat(result.cancellation().items()).extracting(OrderPartialCancellationResponse.Item::orderItemId)
            .containsExactly(String.valueOf(ITEM_A), String.valueOf(ITEM_B));
    }

    @Test
    @DisplayName("미리보기는 접수와 같은 판정 · 같은 코드다 — 047 · 048 · 056 · 035 · 020 · 050 · 055 · 001, 어느 쪽도 쓰지 않는다")
    void quoteRejectsLikeIntake() {
        assertSameRejection(OrderErrorCode.PARTIAL_CANCELLATION_ITEM_INVALID, item(999L, 1));
        assertSameRejection(OrderErrorCode.PARTIAL_CANCELLATION_QUANTITY_EXCEEDED, item(ITEM_A, 2));

        paymentQueryPort = paymentId -> Optional.of(payment(PaymentQueryResult.DONE, false));
        assertSameRejection(OrderErrorCode.PARTIAL_CANCELLATION_NOT_SUPPORTED, item(ITEM_A, 1));
        paymentQueryPort = paymentId -> Optional.of(payment(PaymentQueryResult.DONE, true));

        properties = properties(false, true);
        assertSameRejection(OrderErrorCode.CANCELLATION_UNAVAILABLE, item(ITEM_A, 1));
        properties = properties(true, true);

        givenOrder(OrderStatus.PREPARING);
        assertSameRejection(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, item(ITEM_A, 1));

        quote = domesticQuote(quoteLine(9001, 48_000, 1), quoteLine(9002, 2_000, 1));
        givenOrder(OrderStatus.PAID);
        assertSameRejection(OrderErrorCode.PARTIAL_CANCELLATION_REFUND_NOT_PAYABLE, item(ITEM_B, 1));
        quote = QUOTE;
        givenOrder(OrderStatus.PAID);

        claims.put(new Claim(900L, ORDER, Claim.cancellationRequestKey(ORDER), Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(60_000), PAYMENT, 0, null,
            null, List.of(new ClaimItem(901L, ITEM_A, 1, ClaimItem.Reason.OTHER)), NOW, 2L), 2L);
        assertSameRejection(OrderErrorCode.CANCELLATION_ALREADY_REJECTED, item(ITEM_B, 1));
        assertCode(() -> facade().quotePartialCancellation(new OrderPartialCancellationQuoteCommand(MEMBER + 1, ORDER, List.of(item(ITEM_B, 1)))),
            OrderErrorCode.NOT_FOUND_ORDER);

        assertThat(claims.rows).hasSize(1);
        assertThat(histories).isEmpty();
        assertThat(paymentCalls).isEmpty();
    }

    // ---- PR-4b 결제 검토 LOW-1 — 판정 · 결제수단 확인의 거절 뒤 재생 ----

    @Test
    @DisplayName("LOW-1 — 판정의 재생 조회 뒤 같은 키 · 같은 본문의 처음 요청이 남은 수량 전부를 접수 · 환불해 결제수단 확인이 056(전액 취소된 결제)이면 재생이다")
    void sameKeyRetryRejectedByPaymentCheckReplays() {
        UUID key = UUID.randomUUID();
        Claim winner = Claim.requestPartialCancellation(800L, orderRows.get(ORDER), key, Map.of(), Map.of(ITEM_A, 1, ITEM_B, 2), PAYMENT, OrderCancelReason.OTHER,
            new AtomicLong(8_000)::incrementAndGet, NOW, LEASE);
        paymentQueryPort = paymentId -> {
            events.add("query payment");
            // 같은 키의 처음 요청이 그 사이 접수 · 환불 · 정리를 마쳤다 — 결제는 전액 취소, 주문은 취소 완료
            claims.put(winner, 0L);
            orderRows.put(ORDER, with(orderRows.get(ORDER), OrderStatus.CANCELED, orderRows.get(ORDER).version() + 1));
            return Optional.of(payment("CANCELED", true));
        };

        OrderPartialCancellationInfo replay = cancel(key, null, item(ITEM_B, 2), item(ITEM_A, 1));

        assertThat(replay.created()).isFalse();
        assertThat(replay.claim().id()).isEqualTo(800L);
        assertThat(replay.orderStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(replay.refund().amount()).isEqualTo(60_000L);
        assertThat(events).contains("query payment").doesNotContain("lock order");
        assertThat(paymentCalls).isEmpty();
    }

    @Test
    @DisplayName("LOW-1 — 판정이 주문을 읽은 뒤 같은 키의 처음 요청이 커밋해 상태 판정이 020 이면 재생이다. 재생이 없으면 처음 거절 그대로, 게이트(035)는 재생을 보지 않는다")
    void sameKeyRetryRejectedByStatusReplays() {
        UUID key = UUID.randomUUID();
        Claim winner = Claim.requestPartialCancellation(800L, order(OrderStatus.PAID), key, Map.of(), Map.of(ITEM_A, 1), PAYMENT, OrderCancelReason.OTHER,
            new AtomicLong(8_000)::incrementAndGet, NOW, LEASE);
        givenOrder(OrderStatus.CANCEL_REQUESTED);
        AtomicLong reads = new AtomicLong();
        // 판정의 주문 읽기(1번째) 뒤 · 재생 판정의 주문 읽기(2번째) 전에 처음 요청의 클레임이 커밋된다
        onMemberOrderRead = () -> {
            if (reads.incrementAndGet() == 2) {
                claims.put(winner, 0L);
            }
        };

        OrderPartialCancellationInfo replay = cancel(key, null, item(ITEM_A, 1));

        assertThat(replay.created()).isFalse();
        assertThat(replay.claim().id()).isEqualTo(800L);
        assertThat(replay.orderStatus()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(events).doesNotContain("query payment", "lock order");

        onMemberOrderRead = () -> { };
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 1)), OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID);

        givenOrder(OrderStatus.PAID);
        properties = properties(false, true);
        events.clear();
        assertCode(() -> cancel(UUID.randomUUID(), null, item(ITEM_B, 1)), OrderErrorCode.CANCELLATION_UNAVAILABLE);
        assertThat(events).as("게이트 거절은 재생 판정을 다시 부르지 않는다").containsOnlyOnce("read order");
    }

    // ---- 도메인 · 팩토리 · 설정 ----

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("Order#requestPartialCancellation — 결제 완료만 취소 요청으로 가고 그 밖(취소 요청 포함 — 멱등 분기 없음)은 전이 예외다")
    void orderPartialCancellationTransition(OrderStatus status) {
        Order order = order(status);
        if (status == OrderStatus.PAID) {
            assertThat(order.requestPartialCancellation().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        } else {
            assertThatThrownBy(order::requestPartialCancellation).isInstanceOf(OrderStatusTransitionException.class);
        }
        Order unsaved = new Order(ORDER, MEMBER, OrderStatus.PAID, order.quote(), order.itemIds(), order.shippingAddress(), RESERVATION, order.paymentDueAt(),
            null, null, NOW, null);
        assertThatThrownBy(unsaved::requestPartialCancellation).isInstanceOf(OrderStatusTransitionException.class);
    }

    @Test
    @DisplayName("Claim.requestPartialCancellation — 환불액을 산식으로 직접 계산하고, 예약 키 · 누적 초과 · 0 이하 환불 · 0 수량을 거부한다")
    void partialCancellationFactoryGuardsInvariants() {
        Order order = order(OrderStatus.PAID);
        Claim claim = Claim.requestPartialCancellation(1L, order, UUID.randomUUID(), Map.of(ITEM_A, 1), Map.of(ITEM_B, 1), PAYMENT, OrderCancelReason.OTHER,
            new AtomicLong(10)::incrementAndGet, NOW, LEASE);

        assertThat(claim.expectedRefund()).isEqualTo(krw(10_000));
        assertThat(claim.items()).extracting(ClaimItem::orderItemId, ClaimItem::quantity).containsExactly(org.assertj.core.groups.Tuple.tuple(ITEM_B, 1));
        assertThat(CancellationRefundPolicy.breakdownOf(order, claim)).isEqualTo(CancellationRefundPolicy.breakdown(order, Map.of(ITEM_A, 1), Map.of(ITEM_B, 1)));
        assertThatThrownBy(() -> Claim.requestPartialCancellation(1L, order, Claim.cancellationRequestKey(ORDER), Map.of(), Map.of(ITEM_A, 1), PAYMENT,
            OrderCancelReason.OTHER, new AtomicLong(10)::incrementAndGet, NOW, LEASE)).as("예약 키").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestPartialCancellation(1L, order, UUID.randomUUID(), Map.of(ITEM_B, 2), Map.of(ITEM_B, 1), PAYMENT,
            OrderCancelReason.OTHER, new AtomicLong(10)::incrementAndGet, NOW, LEASE)).as("누적 초과").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestPartialCancellation(1L, order, UUID.randomUUID(), Map.of(), Map.of(ITEM_A, 0), PAYMENT,
            OrderCancelReason.OTHER, new AtomicLong(10)::incrementAndGet, NOW, LEASE)).as("0 수량").isInstanceOf(IllegalArgumentException.class);
        Order cheap = new Order(ORDER, MEMBER, OrderStatus.PAID, domesticQuote(quoteLine(9001, 48_000, 1), quoteLine(9002, 2_000, 1)), order.itemIds(),
            order.shippingAddress(), RESERVATION, order.paymentDueAt(), null, null, NOW, 3L);
        assertThatThrownBy(() -> Claim.requestPartialCancellation(1L, cheap, UUID.randomUUID(), Map.of(), Map.of(ITEM_B, 1), PAYMENT, OrderCancelReason.OTHER,
            new AtomicLong(10)::incrementAndGet, NOW, LEASE)).as("0 이하 환불").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("order.cancellation.partial-enabled — 기본 false 로 바인딩되고, 켜도 재시도 게이트가 닫혀 있으면 부분 취소는 닫혀 있다")
    void partialFlagBindsWithDefaultOff() {
        OrderCancellationProperties defaults = bind(Map.of("order.cancellation.retry.enabled", "true"));
        OrderCancellationProperties enabled = bind(Map.of("order.cancellation.retry.enabled", "true", "order.cancellation.partial-enabled", "true"));
        OrderCancellationProperties retryOff = bind(Map.of("order.cancellation.partial-enabled", "true"));

        assertThat(defaults.partialEnabled()).isFalse();
        assertThat(defaults.partialCancellationOpen()).isFalse();
        assertThat(enabled.partialCancellationOpen()).isTrue();
        assertThat(retryOff.partialEnabled()).isTrue();
        assertThat(retryOff.partialCancellationOpen()).isFalse();
        assertThat(new OrderCancellationProperties(false, enabled.retry()).partialEnabled()).as("호환 생성자는 꺼짐").isFalse();
    }

    // ---- 도우미 ----

    private static OrderCancellationProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bind("order.cancellation", OrderCancellationProperties.class).get();
    }

    private static OrderCancellationProperties properties(boolean partialEnabled, boolean retryEnabled) {
        return new OrderCancellationProperties(false, new OrderCancellationProperties.Retry(retryEnabled, Duration.ofMinutes(1), 50, 3, Duration.ofMinutes(1),
            Duration.ofHours(1), LEASE), partialEnabled);
    }

    private static PaymentQueryResult payment(String status, Boolean partialCancelable) {
        return new PaymentQueryResult(PAYMENT, ORDER, MEMBER, status, krw(60_000), NOW, "카드", partialCancelable);
    }

    private void givenOrder(OrderStatus status) {
        orderRows.put(ORDER, order(status));
    }

    private Order order(OrderStatus status) {
        Order placed = Order.place(ORDER, MEMBER, quote, new AtomicLong(100)::incrementAndGet, address("KR"), RESERVATION, NOW);
        return new Order(ORDER, MEMBER, status, placed.quote(), placed.itemIds(), placed.shippingAddress(), RESERVATION, placed.paymentDueAt(), null, null,
            NOW, 3L);
    }

    private static Order with(Order order, OrderStatus status, long version) {
        return new Order(order.id(), order.memberId(), status, order.quote(), order.itemIds(), order.shippingAddress(), order.stockReservationId(),
            order.paymentDueAt(), order.shippedAt(), order.deliveredAt(), order.createdAt(), version);
    }

    /** 미리보기와 접수가 같은 코드로 거절한다. */
    private void assertSameRejection(OrderErrorCode code, OrderPartialCancellationCommand.Item... items) {
        assertCode(() -> quote(items), code);
        assertCode(() -> cancel(UUID.randomUUID(), null, items), code);
    }

    private void assertNothingWritten() {
        assertThat(claims.rows).isEmpty();
        assertThat(histories).isEmpty();
        assertThat(paymentCalls).isEmpty();
        assertThat(orderRows.get(ORDER).status()).isEqualTo(OrderStatus.PAID);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, OrderErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    /** 클레임 저장소 가짜 — 버전 대조(낡은 쓰기는 낙관적 락 예외) · 요청 키 유니크 · 수량 합 질의 · 호출 순서 기록. */
    private static final class InMemoryClaims implements ClaimRepositoryPort {
        private final Map<Long, Claim> rows = new LinkedHashMap<>();
        private final List<String> events;

        private InMemoryClaims(List<String> events) {
            this.events = events;
        }

        Claim put(Claim claim, long version) {
            Claim stored = new Claim(claim.id(), claim.orderId(), claim.requestKey(), claim.type(), claim.status(), claim.expectedRefund(), claim.paymentId(),
                claim.attemptCount(), claim.nextAttemptAt(), claim.failureCode(), claim.decision(), claim.approval(), claim.items(),
                claim.requestedAt() == null ? NOW : claim.requestedAt(), version);
            rows.put(claim.id(), stored);
            return stored;
        }

        @Override
        public Optional<Claim> findByOrderIdAndRequestKey(long orderId, UUID requestKey) {
            return rows.values().stream().filter(claim -> claim.orderId() == orderId && claim.requestKey().equals(requestKey)).findFirst();
        }

        @Override
        public Optional<Claim> findById(long claimId) {
            return Optional.ofNullable(rows.get(claimId));
        }

        @Override
        public List<Claim> findAllByOrderId(long orderId) {
            return rows.values().stream().filter(claim -> claim.orderId() == orderId).sorted(Comparator.comparingLong(Claim::id).reversed()).toList();
        }

        @Override
        public Optional<Claim> findByIdForUpdate(long claimId) {
            return Optional.ofNullable(rows.get(claimId));
        }

        @Override
        public Map<Long, Long> sumRequestedReturnQuantities(long orderId) {
            return Map.of();
        }

        @Override
        public Map<Long, Long> sumCanceledQuantities(long orderId) {
            return rows.values().stream().filter(claim -> claim.orderId() == orderId && claim.reservesCancellationQuantity())
                .flatMap(claim -> claim.items().stream())
                .collect(Collectors.groupingBy(ClaimItem::orderItemId, Collectors.summingLong(ClaimItem::quantity)));
        }

        @Override
        public Map<Long, Map<Long, Long>> sumCanceledQuantitiesByOrderIds(Collection<Long> orderIds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<Long> findOrderIdsBlockingCustomerCancellation(Collection<Long> orderIds) {
            return rows.values().stream().filter(claim -> orderIds.contains(claim.orderId()) && claim.blocksCustomerCancellation()).map(Claim::orderId)
                .collect(Collectors.toSet());
        }

        @Override
        public boolean existsFulfillmentHoldingCancellation(long orderId) {
            return rows.values().stream().anyMatch(claim -> claim.orderId() == orderId && claim.holdsFulfillment());
        }

        @Override
        public Claim insert(Claim claim) {
            if (rows.values().stream().anyMatch(row -> row.orderId() == claim.orderId() && row.requestKey().equals(claim.requestKey()))) {
                throw new ClaimRequestKeyConflictException();
            }
            events.add("insert claim");
            return put(claim, 0L);
        }

        @Override
        public Claim update(Claim claim) {
            Claim current = rows.get(claim.id());
            if (current == null || !Objects.equals(current.version(), claim.version())) {
                throw new ObjectOptimisticLockingFailureException("ClaimEntity", claim.id());
            }
            events.add("update claim " + claim.status());
            return put(claim, claim.version() + 1);
        }

        @Override
        public List<Claim> findCancellationRetryTargets(Instant now, int limit) {
            throw new UnsupportedOperationException();
        }
    }
}
