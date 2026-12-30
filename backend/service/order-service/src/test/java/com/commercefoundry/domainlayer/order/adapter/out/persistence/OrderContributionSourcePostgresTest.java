package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery.MAX_APPROVALS;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.orderId;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.orders;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.paidApprovals;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.paidOrders;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.paymentId;
import static com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures.recordedCancellations;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery.Reference;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation.Decision;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation.Status;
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
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntToLongFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.order.adapter.out.persistence.OrderContributionSourcePostgresTest$SourceSql"
})
@Import({OrderReturnTestConfig.class, QuerydslConfigurer.class, OrderContributionSourceQueryAdapter.class, OrderContributionSourceProcessor.class})
class OrderContributionSourcePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final AtomicLong IDS = new AtomicLong(9_000_000_000_000_000L);
    private static final AtomicLong DAYS = new AtomicLong();
    private static final CurrencyCode KRW = CurrencyCode.KRW;
    private static final int CHUNK = 500;
    private static final JsonMapper JSON = JsonMapper.builder().build();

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
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean
    private OrderContributionSourceQueryAdapter queryAdapter;

    /** 저장소가 시험 스레드에서 실제로 보낸 SQL. */
    public static class SourceSql implements StatementInspector {
        private static final ThreadLocal<List<String>> SENT = ThreadLocal.withInitial(ArrayList::new);

        @Override
        public String inspect(String sql) {
            SENT.get().add(sql);
            return sql;
        }
    }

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

            var fixed = processor.observe(observation(from, List.of()));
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
            assertThat(fixed.paidOrders()).extracting(OrderRow::orderId).containsExactly(first.id(), second.id());
            assertThat(processor.observe(observation(from, List.of())).paidOrders()).extracting(OrderRow::orderId)
                .containsExactly(late.id(), first.id(), second.id());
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

    @Test
    void observesExactStoredDecisionsAndIndependentPaidScope() {
        Instant from = window();
        Order canceled = paid(from, OrderStatus.CANCELED);
        Order canceledBeforePayment = canceledWithoutApproval(from);
        Order unexpectedPaid = paid(from, OrderStatus.PAID);
        Reference applied = paidReference(canceled, from);
        Reference rejected = new Reference(canceledBeforePayment.id(), id(), from, KRW);
        Reference withoutApprovalTime = new Reference(canceled.id(), id(), from, KRW);
        Reference mismatchedCurrency = new Reference(canceled.id(), id(), from, KRW);
        Reference mismatchedTime = new Reference(canceled.id(), id(), from, KRW);
        Reference differentOrder = new Reference(id(), id(), from, KRW);
        Reference absent = new Reference(id(), id(), from, KRW);
        long rejectedRow = id();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            payments.insert(OrderPayment.canceledAfterConfirmation(rejectedRow, canceledBeforePayment.id(), rejected.paymentId(), canceledBeforePayment.memberId(),
                canceledBeforePayment.quote().totalAmount(), from, canceledBeforePayment.stockReservationId(), UUID.randomUUID(), id()));
            payments.insert(OrderPayment.rejected(id(), canceled.id(), withoutApprovalTime.paymentId(), canceled.memberId(),
                canceled.quote().totalAmount(), null, OrderPayment.Result.REJECTED_PAYMENT_NOT_DONE, UUID.randomUUID()));
            payments.insert(OrderPayment.rejected(id(), canceled.id(), mismatchedCurrency.paymentId(), canceled.memberId(),
                Money.of(100, CurrencyCode.USD), from, OrderPayment.Result.REJECTED_PAYMENT_MISMATCH, UUID.randomUUID()));
            payments.insert(OrderPayment.rejected(id(), canceled.id(), mismatchedTime.paymentId(), canceled.memberId(),
                canceled.quote().totalAmount(), from.minus(1, ChronoUnit.MICROS), OrderPayment.Result.REJECTED_ALREADY_PAID, UUID.randomUUID()));
            payments.insert(OrderPayment.rejected(id(), canceled.id(), differentOrder.paymentId(), canceled.memberId(),
                canceled.quote().totalAmount(), from, OrderPayment.Result.REJECTED_ALREADY_PAID, UUID.randomUUID()));
        });
        var query = observation(from, List.of(applied, rejected, withoutApprovalTime, mismatchedCurrency, mismatchedTime, differentOrder, absent));

        var observed = processor.observe(query);

        assertThat(observed.from()).isEqualTo(query.from());
        assertThat(observed.to()).isEqualTo(query.to());
        assertThat(observed.currency()).isEqualTo(KRW);
        assertThat(observed.readStartedAt()).isAfterOrEqualTo(query.to());
        assertThat(observed.paidOrders()).extracting(OrderRow::orderId).containsExactly(canceled.id(), unexpectedPaid.id());
        assertThat(observed.expectedDecisions()).extracting(Decision::status).containsExactly(Status.APPLIED, Status.REJECTION_RECORDED,
            Status.REFERENCE_MISMATCH, Status.REFERENCE_MISMATCH, Status.REFERENCE_MISMATCH, Status.REFERENCE_MISMATCH, Status.UNOBSERVED);
        assertThat(observed.expectedDecisions().getFirst().recordedResult()).isEqualTo(OrderPayment.Result.PAID);
        assertThat(observed.expectedDecisions().get(1)).isEqualTo(new Decision(rejected, Status.REJECTION_RECORDED, rejectedRow,
            OrderPayment.Result.REJECTED_ORDER_CANCELED, true, null));
        assertThat(observed.expectedDecisions().subList(2, 7)).allSatisfy(decision -> {
            assertThat(decision.orderPaymentId()).isNull();
            assertThat(decision.recordedResult()).isNull();
        });

        var usd = new Reference(canceled.id(), mismatchedCurrency.paymentId(), from, CurrencyCode.USD);
        var usdObservation = processor.observe(new OrderContributionObservationQuery(query.from(), query.to(), CurrencyCode.USD, List.of(usd)));
        assertThat(usdObservation.paidOrders()).isEmpty();
        assertThat(usdObservation.expectedDecisions()).singleElement().satisfies(decision -> {
            assertThat(decision.status()).isEqualTo(Status.REJECTION_RECORDED);
            assertThat(decision.recordedResult()).isEqualTo(OrderPayment.Result.REJECTED_PAYMENT_MISMATCH);
        });
    }

    @Test
    void materializedObservationKeepsBothPagesAndDecisionsAcrossAConcurrentCommit() {
        Instant from = window();
        Order first = paid(from, OrderStatus.PAID);
        Order second = paid(from.plusSeconds(1), OrderStatus.PAID);
        Order canceled = canceledWithoutApproval(from);
        Reference rejection = new Reference(canceled.id(), id(), from, KRW);
        long rejectedRow = id();
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> payments.insert(OrderPayment.canceledAfterConfirmation(rejectedRow, canceled.id(), rejection.paymentId(),
            canceled.memberId(), canceled.quote().totalAmount(), from, canceled.stockReservationId(), UUID.randomUUID(), id())));
        var query = observation(from, List.of(paidReference(first, from), rejection));
        var scope = new OrderContributionSourceQuery(query.from(), query.to(), KRW, 50, null, null);
        var writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Instant restorationTime = Instant.now().truncatedTo(ChronoUnit.MICROS);

        doAnswer(invocation -> {
            var approvals = invocation.callRealMethod();
            // 승인 SELECT 이후 두 주문의 확정 취소와 선점 복원 표시가 하나의 커밋으로 바뀐다.
            writer.executeWithoutResult(status -> {
                for (var order : List.of(first, second)) {
                    long refund = claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, false);
                    refundLine(refund, order.itemIds().getFirst(), 1);
                }
                assertThat(payments.markRestored(rejectedRow, restorationTime)).isTrue();
            });
            return approvals;
        }).doCallRealMethod().when(queryAdapter).findApprovals(scope, MAX_APPROVALS + 1);

        // 외부 트랜잭션이 기본 격리여도 고정 관측이 그 격리를 상속하지 않는다.
        var before = tx.execute(status -> processor.observe(query));
        var after = processor.observe(query);

        assertThat(before.paidOrders()).extracting(OrderRow::orderId).containsExactly(first.id(), second.id());
        assertThat(after.paidOrders()).extracting(OrderRow::orderId).containsExactly(first.id(), second.id());
        assertThat(before.paidOrders()).allSatisfy(row -> assertThat(row.refunds()).isEmpty());
        assertThat(after.paidOrders()).allSatisfy(row -> assertThat(row.refunds()).hasSize(1));
        assertThat(before.expectedDecisions().getLast()).isEqualTo(new Decision(rejection, Status.REJECTION_RECORDED, rejectedRow,
            OrderPayment.Result.REJECTED_ORDER_CANCELED, true, null));
        assertThat(after.expectedDecisions().getLast()).isEqualTo(new Decision(rejection, Status.REJECTION_RECORDED, rejectedRow,
            OrderPayment.Result.REJECTED_ORDER_CANCELED, true, restorationTime));

        // 고정 목록의 두 번째 행을 새 조회 이후에도 읽으면 원래 시점의 값이 유지된다.
        assertThat(before.paidOrders().subList(1, 2)).singleElement().satisfies(row -> assertThat(row.refunds()).isEmpty());
    }

    @Test
    void rejectsInvalidOrOversizedObservationWithoutReturningPartialData() {
        Instant from = window();
        Reference valid = new Reference(id(), id(), from, KRW);
        var tooMany = IntStream.rangeClosed(0, MAX_APPROVALS).mapToObj(i -> new Reference(id(), id(), from, KRW)).toList();
        for (var query : List.of(observation(from, tooMany), observation(from, List.of(valid, valid)),
            observation(from, List.of(new Reference(id(), id(), from.plus(1, ChronoUnit.DAYS), KRW))),
            observation(from, List.of(new Reference(id(), id(), from, CurrencyCode.USD))))) {
            assertObservationRejected(query);
        }

        var query = observation(from, bulkReferences(paidOrders(jdbc, MAX_APPROVALS, 1, from), MAX_APPROVALS, from));
        var observed = processor.observe(query);
        assertThat(observed.paidOrders()).extracting(OrderRow::orderId)
            .isEqualTo(query.expectedApprovals().stream().map(Reference::orderId).toList());
        assertThat(observed.expectedDecisions()).extracting(Decision::reference).isEqualTo(query.expectedApprovals());
        assertThat(observed.expectedDecisions()).extracting(Decision::status).containsOnly(Status.APPLIED);

        paid(from, OrderStatus.PAID);
        assertObservationRejected(query);
        assertObservationRejected(observation(from, List.of()));
    }

    @Test
    void readsTheWholePeriodInAFixedNumberOfStatements() {
        Instant from = window();
        long base = paidOrders(jdbc, CHUNK + 1, 1, from);
        // 승인 1 + 판정 2 + 묶음 2 × (주문 · 라인 · 환불)
        assertStatements(9, observation(from, bulkReferences(base, CHUNK + 1, from)));
        // 두 묶음 모두 환불이 있으면 환불 라인도 읽는다.
        recordedCancellations(jdbc, base, 1, CHUNK + 1);
        assertStatements(11, observation(from, bulkReferences(base, CHUNK + 1, from)));

        Instant full = window();
        long fullBase = paidOrders(jdbc, MAX_APPROVALS, 3, full);
        recordedCancellations(jdbc, fullBase, 1, MAX_APPROVALS);
        assertStatements(11, observation(full, bulkReferences(fullBase, MAX_APPROVALS, full)));
        // 기간에 PAID 가 없으면 승인과 판정만 읽는다.
        Instant empty = window();
        assertStatements(3, observation(empty, bulkReferences(id(), MAX_APPROVALS, empty)));
    }

    @Test
    void laterChunksKeepTheFirstSnapshotWhenAnotherTransactionCommitsBetweenThem() {
        Instant from = window();
        int late = CHUNK + 2;
        long base = orders(jdbc, late, 1, from);
        paidApprovals(jdbc, base, 1, CHUNK + 1, 1, from);
        var query = observation(from, bulkReferences(base, late, from));
        var writer = new TransactionTemplate(transactionManager);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(invocation -> {
            var firstChunk = invocation.callRealMethod();
            // 둘째 묶음의 주문에 환불이 기록되고 새 주문의 승인이 반영된다.
            writer.executeWithoutResult(status -> {
                recordedCancellations(jdbc, base, CHUNK + 1, CHUNK + 1);
                paidApprovals(jdbc, base, late, late, 1, from);
            });
            return firstChunk;
        }).doCallRealMethod().when(queryAdapter).findRecordedRefunds(anyList());

        var before = processor.observe(query);
        var after = processor.observe(query);

        assertThat(before.paidOrders()).hasSize(CHUNK + 1).allSatisfy(row -> assertThat(row.refunds()).isEmpty());
        assertThat(before.expectedDecisions().getLast().status()).isEqualTo(Status.UNOBSERVED);
        assertThat(after.paidOrders()).hasSize(late);
        assertThat(after.paidOrders().get(CHUNK).refunds()).hasSize(1);
        assertThat(after.expectedDecisions().getLast().status()).isEqualTo(Status.APPLIED);
    }

    @Test
    void rejectsMoreLinesThanTheEvidenceCanHoldBeforeReadingTheNextChunk() {
        Instant within = window();
        paidOrders(jdbc, CHUNK, 30, within);
        assertThat(processor.observe(observation(within, List.of())).paidOrders()).hasSize(CHUNK)
            .allSatisfy(order -> assertThat(order.lines()).hasSize(30));

        Instant beyond = window();
        paidOrders(jdbc, CHUNK + 1, 30, beyond);
        assertObservationRejected(observation(beyond, List.of()));

        Instant firstChunkOver = window();
        paidOrders(jdbc, CHUNK + 1, 31, firstChunkOver);
        clearInvocations(queryAdapter);
        assertObservationRejected(observation(firstChunkOver, List.of()));
        verify(queryAdapter).findOrders(anyList());
    }

    /** 승인 목록은 승인 시각 인덱스가 없어 테이블을 훑는다. 그 시간은 합격 기준이 아니라 기록이다. */
    @Test
    void looksUpEveryChunkThroughUniqueIndexesAmongOrdersOutsideThePeriod() {
        Instant from = window();
        long outside = paidOrders(jdbc, 20_000, 2, Instant.parse("2020-01-01T00:00:00Z"));
        recordedCancellations(jdbc, outside, 1, 20_000);
        // 환불 라인은 8만 건에서도 전체를 훑는 해시 조인이 더 싸다. 인덱스를 고르는 규모까지 늘린다.
        jdbc.update("""
            insert into orders.claim_item (id, created_at, updated_at, claim_id, order_item_id, quantity, reason)
            select ? + n, now(), now(), ? + n, ? + n, 1, 'OTHER' from generate_series(20001, 200000) n
            """, outside, outside, outside);
        long base = paidOrders(jdbc, MAX_APPROVALS, 2, from);
        recordedCancellations(jdbc, base, 1, MAX_APPROVALS);
        for (var table : List.of("orders", "order_item", "order_payment", "claim", "claim_item")) {
            jdbc.execute("analyze orders." + table);
        }
        var query = observation(from, bulkReferences(base, MAX_APPROVALS, from));
        SourceSql.SENT.get().clear();
        long started = System.nanoTime();
        assertThat(processor.observe(query).paidOrders()).hasSize(MAX_APPROVALS);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
        // 승인, 첫 묶음의 주문 · 라인 · 환불 · 환불 라인, 둘째 묶음, 판정 순서다.
        var sent = List.copyOf(SourceSql.SENT.get());
        assertThat(sent).hasSize(11);

        var orderIds = padded(n -> orderId(base, n));
        var paymentIds = padded(n -> paymentId(base, n));
        assertIndexLookup(sent.get(1), "orders_pkey", CHUNK, orderIds);
        assertIndexLookup(sent.get(2), "uk_order_item_order_id_line_no", 2 * CHUNK, orderIds);
        assertIndexLookup(sent.get(3), "uk_claim_order_id_request_key", CHUNK, withStatuses(orderIds));
        assertIndexLookup(sent.get(4), "uk_claim_item_claim_id_order_item_id", CHUNK, withStatuses(orderIds));
        assertIndexLookup(sent.get(9), "uk_order_payment_payment_id", CHUNK, paymentIds);

        var approvals = explain(sent.getFirst(), "PAID", Timestamp.from(from), Timestamp.from(query.to()), "KRW", MAX_APPROVALS + 1);
        assertThat(approvals.at("/Plan/Actual Rows").asLong()).as(approvals.toString()).isEqualTo(MAX_APPROVALS);
        System.out.println("#362 주문 관측 rows=1000 table=21000 observeMs=" + elapsedMs
            + " approvalsExecutionTimeMs=" + approvals.path("Execution Time").asDouble());
    }

    private void assertIndexLookup(String sql, String index, int rows, Object... arguments) {
        var plan = explain(sql, arguments);
        assertThat(plan.at("/Plan/Actual Rows").asLong()).as(plan.toString()).isEqualTo(rows);
        assertThat(plan.toString()).contains("\"Index Name\":\"" + index + "\"").doesNotContain("Seq Scan");
    }

    /** 실행된 SQL 을 같은 인자로 EXPLAIN 한다. 인자 순서가 어긋나면 행 수가 맞지 않는다. */
    private JsonNode explain(String sql, Object... arguments) {
        return JSON.readTree(jdbc.queryForObject("explain (analyze, format json) " + sql, String.class, arguments)).get(0);
    }

    /** Hibernate 는 IN 절 인자를 2의 거듭제곱까지 마지막 값으로 채운다. */
    private static Object[] padded(IntToLongFunction idOf) {
        return IntStream.rangeClosed(1, 512).mapToObj(n -> idOf.applyAsLong(Math.min(n, CHUNK))).toArray();
    }

    private static Object[] withStatuses(Object[] orderIds) {
        return Stream.concat(Arrays.stream(orderIds), Stream.of("REFUNDED", "RESTORATION_FAILED", "COMPLETED", "COMPLETED")).toArray();
    }

    private void assertStatements(long expected, OrderContributionObservationQuery query) {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        processor.observe(query);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(expected);
    }

    private static List<Reference> bulkReferences(long base, int count, Instant approvedAt) {
        return IntStream.rangeClosed(1, count).mapToObj(n -> new Reference(orderId(base, n), paymentId(base, n), approvedAt, KRW)).toList();
    }

    private void assertObservationRejected(OrderContributionObservationQuery query) {
        assertThatThrownBy(() -> processor.observe(query)).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.CONTRIBUTION_SOURCE_QUERY_INVALID));
    }

    private Reference paidReference(Order order, Instant approvedAt) {
        long paymentId = payments.findPaidByOrderId(order.id()).orElseThrow().paymentId();
        return new Reference(order.id(), paymentId, approvedAt, order.quote().totalAmount().currency());
    }

    private static OrderContributionObservationQuery observation(Instant from, List<Reference> expected) {
        return new OrderContributionObservationQuery(from, from.plus(1, ChronoUnit.DAYS), KRW, expected);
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

    private Order canceledWithoutApproval(Instant at) {
        var quote = domesticQuote(quoteLine(101, 1_000, 3));
        var order = Order.place(id(), 7L, quote, OrderContributionSourcePostgresTest::id, address("KR"), id(), at.plusSeconds(600));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            orders.insert(order, OrderStatusHistory.created(id(), order));
            jdbc.update("update orders.orders set status = 'CANCELED' where id = ?", order.id());
        });
        return order;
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
