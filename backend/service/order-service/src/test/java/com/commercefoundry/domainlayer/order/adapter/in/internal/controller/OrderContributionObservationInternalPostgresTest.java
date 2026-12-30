package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery.MAX_APPROVALS;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCustomOptions;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuote;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuoteLine;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.ShippingFeeQuote;
import com.commercefoundry.domainlayer.order.support.OrderContributionBulkFixtures;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class OrderContributionObservationInternalPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final String PATH = "/internal/v1/orders/contribution-cohort-observations/query";
    private static final String SELF = "order-service";
    private static final String CALLER = "operations-service";
    private static final AtomicLong IDS = new AtomicLong(9_007_199_254_740_993L);
    private static final AtomicLong DAYS = new AtomicLong();

    @Autowired private MockMvcTester mvc;
    @Autowired private OrderRepositoryPort orders;
    @Autowired private OrderPaymentRepositoryPort payments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private OrderContributionSourceQueryPort queryPort;

    @Test
    void exposesPaidRowsWithLinesAndRefundsAndSeparateStoredDecisions() {
        Instant from = window();
        var applied = transactions.execute(status -> paid(from));
        long rejectedOrder = id();
        long rejectedPayment = id();
        long rejectedRow = id();
        long mismatchedPayment = id();
        long absentOrder = id();
        long absentPayment = id();
        long claimId = id();
        transactions.executeWithoutResult(status -> {
            payments.insert(OrderPayment.rejected(rejectedRow, rejectedOrder, rejectedPayment, 7L, applied.order().quote().totalAmount(), from,
                OrderPayment.Result.REJECTED_ORDER_NOT_FOUND, UUID.randomUUID()));
            payments.insert(OrderPayment.rejected(id(), absentOrder, mismatchedPayment, 7L, applied.order().quote().totalAmount(), null,
                OrderPayment.Result.REJECTED_PAYMENT_NOT_DONE, UUID.randomUUID()));
            recordedCancellation(applied, claimId);
        });

        String references = String.join(",", reference(applied.order().id(), applied.paymentId(), from), reference(rejectedOrder, rejectedPayment, from),
            reference(absentOrder, mismatchedPayment, from), reference(absentOrder, absentPayment, from));
        var result = query(body(from, references));

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap()
            .containsOnlyKeys("from", "to", "currency", "readStartedAt", "paidOrders", "expectedDecisions");
        assertThat(result).bodyJson().extractingPath("$.dataBody.from").isEqualTo(from.toString());
        assertThat(result).bodyJson().extractingPath("$.dataBody.to").isEqualTo(from.plus(1, ChronoUnit.DAYS).toString());
        assertThat(result).bodyJson().extractingPath("$.dataBody.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.readStartedAt").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders").asArray().hasSize(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0]").asMap()
            .containsOnlyKeys("orderId", "paymentId", "approvedAt", "currency", "itemsAmount", "shippingFee", "totalAmount", "lines", "refunds");
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].orderId").isEqualTo(Long.toString(applied.order().id()));
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].paymentId").isEqualTo(Long.toString(applied.paymentId()));
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].lines[0].lineId")
            .isEqualTo(Long.toString(applied.order().itemIds().getFirst()));
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].lines[0].unitPrice.amount").asNumber().isEqualTo(1000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].refunds[0]").asMap()
            .containsOnlyKeys("claimId", "kind", "recordedRefund", "returnDeduction", "restockState", "lines");
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].refunds[0].claimId").isEqualTo(Long.toString(claimId));
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].refunds[0].recordedRefund.amount").asNumber().isEqualTo(1000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.paidOrders[0].refunds[0].restockState").isEqualTo("NOT_APPLICABLE");
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[*].status").asArray()
            .containsExactly("APPLIED", "REJECTION_RECORDED", "REFERENCE_MISMATCH", "UNOBSERVED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[0]").asMap().containsOnlyKeys("reference", "status",
            "orderPaymentId", "recordedResult", "reservationRestorationClaimRecorded", "reservationRestoredAt");
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[0].orderPaymentId").isEqualTo(Long.toString(applied.rowId()));
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[1].orderPaymentId").isEqualTo(Long.toString(rejectedRow));
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[1].recordedResult").isEqualTo("REJECTED_ORDER_NOT_FOUND");
        assertThat(result).bodyJson().extractingPath("$.dataBody.expectedDecisions[2].reference.paymentId").isEqualTo(Long.toString(mismatchedPayment));
        for (int index : List.of(2, 3)) {
            String path = "$.dataBody.expectedDecisions[" + index + "]";
            assertThat(result).bodyJson().extractingPath(path + ".orderPaymentId").isNull();
            assertThat(result).bodyJson().extractingPath(path + ".recordedResult").isNull();
            assertThat(result).bodyJson().extractingPath(path + ".reservationRestoredAt").isNull();
        }
    }

    @Test
    void distinguishesAnEmptyObservationFromAnEmptyExpectedList() {
        Instant from = window();
        String request = body(from, "").replace("\"currency\":\"KRW\",", "");
        var empty = query(request);

        assertThat(empty).hasStatusOk().bodyJson().extractingPath("$.dataBody.currency").isNull();
        assertThat(empty).bodyJson().extractingPath("$.dataBody.paidOrders").asArray().isEmpty();
        assertThat(empty).bodyJson().extractingPath("$.dataBody.expectedDecisions").asArray().isEmpty();

        transactions.executeWithoutResult(status -> {
            paid(from);
            paid(from, usdQuote());
        });
        var populated = query(request);
        assertThat(populated).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders[*].currency").asArray().containsExactly("KRW", "USD");
        assertThat(populated).bodyJson().extractingPath("$.dataBody.expectedDecisions").asArray().isEmpty();
        assertThat(query(body(from, ""))).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders[*].currency").asArray().containsExactly("KRW");
        var usd = query(body(from, "").replace("\"KRW\"", "\"USD\""));
        assertThat(usd).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders[*].currency").asArray().containsExactly("USD");
        assertThat(usd).bodyJson().extractingPath("$.dataBody.paidOrders[0].itemsAmount.amount").asNumber().isEqualTo(255);
    }

    @Test
    void rejectsEitherReferenceBeyondTheLimitWithoutReturningPartialRows() {
        Instant from = window();
        long base = OrderContributionBulkFixtures.paidOrders(jdbc, MAX_APPROVALS, 1, from);
        String references = IntStream.rangeClosed(1, MAX_APPROVALS)
            .mapToObj(n -> reference(OrderContributionBulkFixtures.orderId(base, n), OrderContributionBulkFixtures.paymentId(base, n), from))
            .collect(Collectors.joining(","));

        var withinLimit = query(body(from, references));
        assertThat(withinLimit).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders").asArray().hasSize(MAX_APPROVALS);
        assertThat(withinLimit).bodyJson().extractingPath("$.dataBody.expectedDecisions").asArray().hasSize(MAX_APPROVALS);
        assertError(query(body(from, references + "," + reference(id(), id(), from))), 400, "ORDER_066");

        transactions.executeWithoutResult(status -> paid(from));
        assertError(query(body(from, references)), 400, "ORDER_066");
    }

    @Test
    void rejectsMalformedReferencesBeforeQuerying() {
        Instant from = window();
        long order = id();
        String reference = reference(order, id(), from);
        String valid = body(from, reference);
        for (String invalid : List.of(body(from, "null"), body(from, reference + "," + reference),
            body(from, reference(id(), id(), from.plus(1, ChronoUnit.DAYS))),
            body(from, reference.replace("\"" + order + "\"", Long.toString(order))),
            body(from, reference.replace(Long.toString(order), "9223372036854775808")),
            body(from, reference.replace(Long.toString(order), "0" + order)),
            body(from, reference.replace("\"" + from + "\"", "1234")), valid.replace("\"currency\":\"KRW\"", "\"currency\":0"),
            valid.substring(0, valid.indexOf(",\"expectedApprovals\"")) + "}")) {
            assertError(query(invalid), 400, "ORDER_066");
        }
        for (String malformed : List.of("{", "null", valid + " {}", valid.replace("\"currency\":\"KRW\"", "\"curency\":\"KRW\""),
            valid.replace("\"currency\":\"KRW\"", "\"currency\":\"KRW\",\"currency\":null"),
            valid.replace("\"expectedApprovals\":[", "\"expectedApprovals\":[],\"expectedApprovals\":["),
            valid.replace("\"orderId\":", "\"orderId\":\"1\",\"orderId\":"))) {
            assertError(query(malformed), 400, "ORDER_100");
        }
        verifyNoInteractions(queryPort);
    }

    @Test
    void blocksUnauthorizedSignedCallersBeforeReadingExistingOrders() {
        Instant from = window();
        transactions.executeWithoutResult(status -> paid(from));
        String request = body(from, "");
        var now = Instant.now();
        var claims = TestServiceTokens.claims(CALLER, SELF).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60))).build();
        String invalidSignature = "Bearer " + TestServiceTokens.sign(TestServiceTokens.OTHER_SECRET, claims);
        String user = "Bearer " + TestTokens.issuer(now).issueAccessToken(7L, MemberRole.ADMIN).tokenValue();
        for (String bearer : List.of(TestServiceTokens.bearer(CALLER, "payment-service"), invalidSignature, user)) {
            SecurityEnvelopeAssertions.assertEnvelope(request(request).header(HttpHeaders.AUTHORIZATION, bearer).exchange().getResponse(),
                SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        SecurityEnvelopeAssertions.assertEnvelope(request(request).exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(request(request).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("payment-service", SELF))
            .exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
        assertThat(query(request)).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders").asArray().hasSize(1);
    }

    @Test
    void returnsUnavailableForRealPostgresReadFailureInsteadOfAnEmptyObservation() throws SQLException {
        String request = body(window(), "");
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.createStatement()) {
                lock.execute("lock table orders.order_payment in access exclusive mode");
                assertError(query(request), 503, "ORDER_068");
            } finally {
                blocker.rollback();
            }
        }
        assertThat(query(request)).hasStatusOk().bodyJson().extractingPath("$.dataBody.paidOrders").asArray().isEmpty();
    }

    private MvcTestResult query(String json) {
        return request(json).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(CALLER, SELF)).exchange();
    }

    private MockMvcTester.MockMvcRequestBuilder request(String json) {
        return mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static void assertError(MvcTestResult response, int status, String code) {
        assertThat(response).hasStatus(status).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private PaidFixture paid(Instant approvedAt) {
        return paid(approvedAt, domesticQuote(quoteLine(101, 1_000, 3)));
    }

    private PaidFixture paid(Instant approvedAt, OrderQuote quote) {
        var placed = Order.place(id(), 7L, quote, OrderContributionObservationInternalPostgresTest::id, address("KR"), id(), approvedAt.plusSeconds(600));
        orders.insert(placed, OrderStatusHistory.created(id(), placed));
        var paid = new Order(placed.id(), placed.memberId(), OrderStatus.PAID, placed.quote(), placed.itemIds(), placed.shippingAddress(),
            placed.stockReservationId(), placed.paymentDueAt(), null, null, null, 1L);
        long rowId = id();
        long paymentId = id();
        payments.insert(OrderPayment.paid(rowId, paid, paymentId, quote.totalAmount(), approvedAt, UUID.randomUUID()));
        jdbc.update("update orders.orders set status = 'PAID' where id = ?", paid.id());
        return new PaidFixture(paid, rowId, paymentId);
    }

    private static OrderQuote usdQuote() {
        var price = Money.of(255, CurrencyCode.USD);
        var zero = Money.zero(CurrencyCode.USD);
        var line = OrderQuoteLine.of(102, 202, "합성 상품", "기본", price, 1, OrderCustomOptions.empty(), false, null, null);
        var fee = new ShippingFeeQuote(zero, zero, false, zero, null, null, 1L, ShippingScope.DOMESTIC, null, null, null);
        return new OrderQuote(CurrencyCode.USD, List.of(line), price, fee, price, "KR");
    }

    private void recordedCancellation(PaidFixture paid, long claimId) {
        var now = java.sql.Timestamp.from(Instant.now());
        jdbc.update("""
            insert into orders.claim (id, created_at, updated_at, order_id, request_key, type, status, expected_refund_amount, expected_refund_currency,
                payment_id, attempt_count, next_attempt_at, version)
            values (?, ?, ?, ?, ?, 'CANCELLATION', 'REFUNDED', ?, 'KRW', ?, 0, ?, 0)
            """, claimId, now, now, paid.order().id(), UUID.randomUUID(), 1_000L, paid.paymentId(), now);
        jdbc.update("insert into orders.claim_item (id, created_at, updated_at, claim_id, order_item_id, quantity, reason) values (?, ?, ?, ?, ?, 1, 'OTHER')",
            id(), now, now, claimId, paid.order().itemIds().getFirst());
    }

    private static String body(Instant from, String references) {
        return "{\"from\":\"%s\",\"to\":\"%s\",\"currency\":\"KRW\",\"expectedApprovals\":[%s]}"
            .formatted(from, from.plus(1, ChronoUnit.DAYS), references);
    }

    private static String reference(long orderId, long paymentId, Instant approvedAt) {
        return """
            {"orderId":"%d","paymentId":"%d","approvedAt":"%s","currency":"KRW"}
            """.formatted(orderId, paymentId, approvedAt);
    }

    private static Instant window() {
        return Instant.parse("2025-08-01T00:00:00.000001Z").plus(2 * DAYS.getAndIncrement(), ChronoUnit.DAYS);
    }

    private static long id() {
        return IDS.incrementAndGet();
    }

    private record PaidFixture(Order order, long rowId, long paymentId) {
    }
}
