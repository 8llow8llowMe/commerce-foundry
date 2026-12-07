package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.Cursor;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderRow;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RecordedRefund;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RefundItem;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RestockState;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderContributionSourceProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.support.OrderReturnTestConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"
})
@Import({OrderReturnTestConfig.class, QuerydslConfigurer.class, OrderContributionSourceQueryAdapter.class, OrderContributionSourceProcessor.class})
class OrderContributionSourcePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final AtomicLong IDS = new AtomicLong(9_000_000_000_000_000L);
    private static final AtomicLong DAYS = new AtomicLong();
    private static final CurrencyCode KRW = CurrencyCode.KRW;

    @Autowired
    private OrderContributionSourceProcessor processor;
    @Autowired
    private OrderRepositoryPort orders;
    @Autowired
    private OrderPaymentRepositoryPort payments;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @MockitoSpyBean
    private OrderContributionSourceQueryAdapter queryAdapter;

    @Test
    void pagesPaidOrdersAtEqualApprovalTimeAndExcludesUpperBoundaryAndRejected() {
        Instant from = window();
        Instant to = from.plus(1, ChronoUnit.DAYS);
        Order first = paid(from, OrderStatus.CANCELED);
        Order second = paid(from, OrderStatus.PAID);
        paid(to, OrderStatus.PAID);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> payments.insert(
            OrderPayment.rejected(id(), first.id(), id(), first.memberId(), first.quote().totalAmount(), from, OrderPayment.Result.REJECTED_ALREADY_PAID,
                UUID.randomUUID())));

        var page = processor.read(new OrderContributionSourceQuery(from, to, KRW, 1, null, null));
        assertThat(page.orders()).extracting(OrderRow::orderId).containsExactly(first.id());
        assertThat(page.next().approvedAt()).isEqualTo(from);
        var next = processor.read(new OrderContributionSourceQuery(from, to, KRW, 1, page.next().approvedAt(), page.next().approvalId()));
        assertThat(next.orders()).extracting(OrderRow::orderId).containsExactly(second.id());
        assertThat(next.next()).isNull();
        assertThat(processor.read(new OrderContributionSourceQuery(from, to, CurrencyCode.USD, 50, null, null)).orders()).isEmpty();
    }

    @Test
    void matchingContinuationPagesCanMissAnEarlierApprovalCommittedAfterTheFirstPage() throws Exception {
        Instant from = window();
        Instant firstAt = from.plusSeconds(60);
        Order first = paid(firstAt, OrderStatus.PAID);
        Order second = paid(from.plusSeconds(120), OrderStatus.PAID);
        long lateApprovalId = id();
        var query = new OrderContributionSourceQuery(from, from.plus(1, ChronoUnit.DAYS), KRW, 1, null, null);
        var written = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                Order late = paid(from, OrderStatus.PAID, lateApprovalId);
                written.countDown();
                await(commit);
                return late;
            }));

            await(written);
            var firstPage = processor.read(query);
            assertThat(firstPage.orders()).extracting(OrderRow::orderId).containsExactly(first.id());
            assertThat(firstPage.next()).isNotNull();
            assertThat(firstPage.next().approvedAt()).isEqualTo(firstAt);
            assertThat(firstPage.next().approvalId()).isLessThan(lateApprovalId);

            var continuation = after(query, firstPage.next());
            var beforeCommit = processor.read(continuation);
            assertThat(beforeCommit.orders()).extracting(OrderRow::orderId).containsExactly(second.id());
            assertThat(beforeCommit.next()).isNull();

            commit.countDown();
            Order late = writer.get(20, TimeUnit.SECONDS);

            // 커서 재조회에서 행 내용과 종료 표시가 같아도 늦게 커밋한 과거 승인은 확인할 수 없다.
            assertThat(processor.read(continuation)).isEqualTo(beforeCommit);
            var restarted = processor.read(new OrderContributionSourceQuery(query.from(), query.to(), query.currency(), 3, null, null));
            assertThat(restarted.orders()).extracting(OrderRow::orderId).containsExactly(late.id(), first.id(), second.id());
            assertThat(restarted.next()).isNull();
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void oneCommitCanAddEqualTimeApprovalsOnBothSidesOfAnExistingCursor() throws Exception {
        Instant from = window();
        long earlierApprovalId = id();
        long firstApprovalId = id();
        long laterApprovalId = id();
        long tailApprovalId = id();
        var query = new OrderContributionSourceQuery(from, from.plus(1, ChronoUnit.DAYS), KRW, 1, null, null);
        var written = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                Order earlier = paid(from, OrderStatus.PAID, earlierApprovalId);
                Order later = paid(from, OrderStatus.PAID, laterApprovalId);
                written.countDown();
                await(commit);
                return List.of(earlier, later);
            }));

            await(written);
            Order first = paid(from, OrderStatus.PAID, firstApprovalId);
            Order tail = paid(from, OrderStatus.PAID, tailApprovalId);
            var firstPage = processor.read(query);
            assertThat(firstPage.orders()).extracting(OrderRow::orderId).containsExactly(first.id());
            assertThat(firstPage.next()).isEqualTo(new Cursor(from, firstApprovalId));
            var continuation = after(query, firstPage.next());
            var beforeCommit = processor.read(continuation);
            assertThat(beforeCommit.orders()).extracting(OrderRow::orderId).containsExactly(tail.id());
            assertThat(beforeCommit.next()).isNull();

            commit.countDown();
            var late = writer.get(20, TimeUnit.SECONDS);
            Order earlier = late.getFirst();
            Order later = late.getLast();

            // 반영 ID 할당 순서와 커밋 순서가 다르다. 같은 커밋의 두 행 중 커서 뒤 행만 후속 페이지에 나타난다.
            // 두 행은 함께 보이거나 함께 보이지 않으므로 이 페이지 연결을 단일 스냅숏에서 읽을 수 없다.
            var secondPage = processor.read(continuation);
            assertThat(secondPage.orders()).extracting(OrderRow::orderId).containsExactly(later.id());
            assertThat(secondPage.next()).isEqualTo(new Cursor(from, laterApprovalId));
            assertThat(processor.read(after(query, secondPage.next()))).isEqualTo(beforeCommit);
            var restarted = processor.read(new OrderContributionSourceQuery(query.from(), query.to(), query.currency(), 4, null, null));
            assertThat(restarted.orders()).extracting(OrderRow::orderId).containsExactly(earlier.id(), first.id(), later.id(), tail.id());
            assertThat(restarted.next()).isNull();
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void readsRefundsFromTheApprovalSnapshotEvenWhenAnotherTransactionCommitsWithinThePage() {
        Instant from = window();
        Order order = paid(from, OrderStatus.PAID);
        long firstLine = order.itemIds().getFirst();
        long secondLine = order.itemIds().getLast();
        long recordedClaim = claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
        refundLine(recordedClaim, firstLine, 1);
        var query = new OrderContributionSourceQuery(from, from.plus(1, ChronoUnit.DAYS), KRW, 50, null, null);
        var writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        doAnswer(invocation -> {
            var approvals = invocation.callRealMethod();
            // 첫 승인 SELECT가 읽기 스냅숏을 잡은 뒤, 원래 조회를 재개하기 전에 환불 헤더와 항목을 함께 커밋한다.
            writer.executeWithoutResult(status -> {
                long newClaim = claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
                refundLine(newClaim, secondLine, 1);
            });
            return approvals;
        }).doCallRealMethod().when(queryAdapter).findApprovals(query, query.size() + 1);

        assertThat(processor.read(query).orders()).singleElement().satisfies(row -> {
            assertThat(row.orderId()).isEqualTo(order.id());
            assertThat(row.refunds()).extracting(RecordedRefund::claimId).containsExactly(recordedClaim);
            assertThat(row.refunds().getFirst().lines()).extracting(RefundItem::lineId).containsExactly(firstLine);
        });

        assertThat(processor.read(query).orders()).singleElement().satisfies(row -> {
            assertThat(row.orderId()).isEqualTo(order.id());
            assertThat(row.refunds()).hasSize(2);
            assertThat(row.refunds().getFirst().claimId()).isEqualTo(recordedClaim);
            assertThat(row.refunds().getLast().lines()).extracting(RefundItem::lineId).containsExactly(secondLine);
        });
    }

    @Test
    void readsRecordedRefundHeadersOnceAndNeverInfersRestockingFromCompleted() {
        Instant from = window();
        Order order = paid(from, OrderStatus.PAID);
        long firstLine = order.itemIds().getFirst();
        long secondLine = order.itemIds().getLast();
        long cancel = claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
        refundLine(cancel, firstLine, 1);
        refundLine(cancel, secondLine, 1);
        long unknown = claim(order, Claim.Type.RETURN, Claim.Status.COMPLETED, true);
        refundLine(unknown, firstLine, 1);
        long noRestock = claim(order, Claim.Type.RETURN, Claim.Status.COMPLETED, false);
        refundLine(noRestock, secondLine, 1);
        long pending = claim(order, Claim.Type.RETURN, Claim.Status.APPROVED, true);
        refundLine(pending, secondLine, 1);

        OrderRow row = read(from).orders().getFirst();

        assertThat(row.totalAmount().amount()).isEqualTo(order.quote().totalAmount().amount());
        assertThat(row.lines()).extracting(line -> line.lineId()).containsExactly(firstLine, secondLine);
        assertThat(row.refunds()).extracting(RecordedRefund::claimId).containsExactly(cancel, unknown, noRestock);
        assertThat(row.refunds()).extracting(RecordedRefund::restockState)
            .containsExactly(RestockState.NOT_APPLICABLE, RestockState.UNKNOWN, RestockState.NOT_REQUESTED);
        assertThat(row.refunds().getFirst().recordedRefund().amount()).isEqualTo(200L);
        assertThat(row.refunds().getFirst().lines()).hasSize(2);
        assertThat(row.refunds().getLast().returnDeduction().amount()).isEqualTo(10L);
    }

    @Test
    void rejectsAnApprovalWithoutAnOrderAndRefundLinesFromAnotherOrder() {
        Instant orphanWindow = window();
        Order orphan = paid(orphanWindow, OrderStatus.PAID);
        jdbc.update("delete from orders.orders where id = ?", orphan.id());
        assertInconsistent(orphanWindow);

        Instant refundWindow = window();
        Order order = paid(refundWindow, OrderStatus.PAID);
        Order other = paid(refundWindow, OrderStatus.PAID);
        long claim = claim(order, Claim.Type.RETURN, Claim.Status.COMPLETED, false);
        refundLine(claim, other.itemIds().getFirst(), 1);
        assertInconsistent(refundWindow);
    }

    @Test
    void rejectsCumulativeRefundQuantityAboveTheOriginalLine() {
        Instant from = window();
        Order order = paid(from, OrderStatus.PAID);
        long first = claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
        long second = claim(order, Claim.Type.RETURN, Claim.Status.COMPLETED, true);
        refundLine(first, order.itemIds().getFirst(), 2);
        refundLine(second, order.itemIds().getFirst(), 2);
        assertInconsistent(from);
    }

    @Test
    void rejectsPartialLineLossAndCumulativeRefundAboveApproval() {
        Instant lineWindow = window();
        Order order = paid(lineWindow, OrderStatus.PAID);
        jdbc.update("delete from orders.order_item where id = ?", order.itemIds().getLast());
        assertInconsistent(lineWindow);

        Instant refundWindow = window();
        Order refunded = paid(refundWindow, OrderStatus.PAID);
        long first = claim(refunded, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
        long second = claim(refunded, Claim.Type.RETURN, Claim.Status.COMPLETED, false);
        refundLine(first, refunded.itemIds().getFirst(), 1);
        refundLine(second, refunded.itemIds().getLast(), 1);
        // 각각 양수이고 승인액 이하라도 두 원천 행의 합이 승인액을 넘으면 실패한다.
        jdbc.update("update orders.claim set expected_refund_amount = ? where id = ?", refunded.quote().totalAmount().amount(), first);
        assertInconsistent(refundWindow);
        jdbc.update("update orders.claim set expected_refund_amount = ? where id = ?", refunded.quote().totalAmount().amount() - 205, first);
        assertInconsistent(refundWindow);
    }

    private OrderContributionSourceInfo read(Instant from) {
        return processor.read(new OrderContributionSourceQuery(from, from.plus(1, ChronoUnit.DAYS), null, 50, null, null));
    }

    private void assertInconsistent(Instant from) {
        assertThatThrownBy(() -> read(from)).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.CONTRIBUTION_SOURCE_INCONSISTENT));
    }

    private static OrderContributionSourceQuery after(OrderContributionSourceQuery query, Cursor cursor) {
        return new OrderContributionSourceQuery(query.from(), query.to(), query.currency(), query.size(), cursor.approvedAt(), cursor.approvalId());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).as("트랜잭션 동기화 신호").isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private Order paid(Instant at, OrderStatus current) {
        return paid(at, current, id());
    }

    private Order paid(Instant at, OrderStatus current, long approvalId) {
        var quote = domesticQuote(quoteLine(101, 1_000, 3), quoteLine(102, 2_000, 3));
        var placed = Order.place(id(), 7L, quote, OrderContributionSourcePostgresTest::id, address("KR"), id(), at.plusSeconds(600));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            orders.insert(placed, OrderStatusHistory.created(id(), placed));
            var paid = new Order(placed.id(), placed.memberId(), OrderStatus.PAID, placed.quote(), placed.itemIds(), placed.shippingAddress(),
                placed.stockReservationId(), placed.paymentDueAt(), null, null, null, 1L);
            payments.insert(OrderPayment.paid(approvalId, paid, id(), quote.totalAmount(), at, UUID.randomUUID()));
            jdbc.update("update orders.orders set status = ? where id = ?", current.name(), placed.id());
        });
        return placed;
    }

    private long claim(Order order, Claim.Type type, Claim.Status status, boolean restock) {
        long claimId = id();
        Long paymentId = jdbc.queryForObject("select payment_id from orders.order_payment where paid_order_id = ?", Long.class, order.id());
        Timestamp now = Timestamp.from(Instant.now());
        boolean returned = type == Claim.Type.RETURN;
        boolean waiting = status == Claim.Status.REFUNDED || status == Claim.Status.APPROVED;
        jdbc.update("""
            insert into orders.claim (id, created_at, updated_at, order_id, request_key, type, status, expected_refund_amount, expected_refund_currency,
                payment_id, attempt_count, next_attempt_at, approved_at, approved_by_member_id, restock, deduction_amount, return_fault, version)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, 0)
            """, claimId, now, now, order.id(), UUID.randomUUID(), type.name(), status.name(), Money.of(200, KRW).amount(), KRW.name(), paymentId,
            waiting ? now : null, returned ? now : null, returned ? 9L : null, returned ? restock : null, returned ? 10L : null, returned ? "SELLER" : null);
        return claimId;
    }

    private void refundLine(long claimId, long lineId, int quantity) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("insert into orders.claim_item (id, created_at, updated_at, claim_id, order_item_id, quantity, reason) values (?, ?, ?, ?, ?, ?, ?)",
            id(), now, now, claimId, lineId, quantity, "OTHER");
    }

    private static Instant window() {
        return Instant.parse("2025-01-01T00:00:00Z").plus(DAYS.getAndIncrement() * 2, ChronoUnit.DAYS);
    }

    private static long id() {
        return IDS.incrementAndGet();
    }
}
