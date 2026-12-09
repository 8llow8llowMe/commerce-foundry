package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

import com.commercefoundry.domainlayer.payment.adapter.out.event.PaymentApprovedMessage;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovedCohortQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentRepositoryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentApprovedReferenceQueryResult;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PgInquiryQueryResult;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentRecoveryProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment",
    "spring.jpa.properties.hibernate.generate_statistics=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PaymentApprovedCohortPostgresTest {

    private static final String PATH = "/internal/v1/payments/approved-cohort";
    private static final Instant FROM = Instant.parse("2026-05-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-06-01T00:00:00Z");
    private static final long BASE = 9_200_000_000_000_000L;
    private static final int RECOVERED_APPROVAL = 10;
    private static final String REFERENCES = "$.dataBody.references";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private ObjectMapper json;
    @Autowired private DataSource dataSource;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PaymentRepositoryPort payments;
    @Autowired private PaymentRecoveryProcessor recovery;
    @MockitoSpyBean private PaymentApprovedCohortQueryPort queryPort;

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from payment.outbox where event_type = ? and aggregate_id = ?",
            PaymentApprovedMessage.EVENT_TYPE, orderId(RECOVERED_APPROVAL));
        jdbc.update("delete from payment.payment where id between ? and ?", BASE, BASE + 500);
    }

    @Test
    void returnsOriginalRecordedReferencesInRangeAndKeepsThemAfterCancellation() {
        insert(2, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null);
        insert(1, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null);
        insert(3, PaymentStatus.DONE, TO.minusNanos(1_000), CurrencyCode.USD, null, null);
        insert(4, PaymentStatus.DONE, FROM.minusNanos(1_000), CurrencyCode.KRW, null, null);
        insert(5, PaymentStatus.DONE, TO, CurrencyCode.KRW, null, null);
        insert(6, PaymentStatus.LATE_APPROVED, FROM, CurrencyCode.KRW, "SYNTHETIC_REJECTED", null);
        insert(7, PaymentStatus.CANCELED, FROM, CurrencyCode.KRW, null, "ADMIN");
        insert(8, PaymentStatus.CANCELED, FROM, CurrencyCode.KRW, "SYNTHETIC_REJECTED", null);
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var before = request(FROM, TO, null, operations());

        assertThat(before).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(statistics.getPrepareStatementCount()).as("승인 참조는 행 수 확인까지 단일 SELECT를 사용한다").isOne();
        assertThat(before).bodyJson().extractingPath("$.dataBody.from").isEqualTo(FROM.toString());
        assertThat(before).bodyJson().extractingPath("$.dataBody.to").isEqualTo(TO.toString());
        assertThat(before).bodyJson().extractingPath("$.dataBody.currency").isNull();
        assertThat(Instant.parse(body(before).at("/dataBody/observedAt").asString())).isAfter(TO);
        assertThat(before).bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(1), id(2), id(3));
        assertThat(before).bodyJson().extractingPath(REFERENCES + "[0].orderId").isEqualTo(orderId(1));
        assertThat(before).bodyJson().extractingPath(REFERENCES + "[2].approvedAt").isEqualTo(TO.minusNanos(1_000).toString());
        var keys = body(before).at("/dataBody/references/0").propertyNames();
        assertThat(keys).containsExactlyInAnyOrder("paymentId", "orderId", "approvedAt", "currency");

        jdbc.update("update payment.payment set status = 'PARTIAL_CANCELED' where id = ?", BASE + 1);
        jdbc.update("update payment.payment set status = 'CANCELED' where id = ?", BASE + 2);

        var after = request(FROM, TO, null, operations());
        assertThat(after).hasStatusOk();
        assertThat(body(after).at("/dataBody/references")).isEqualTo(body(before).at("/dataBody/references"));
        var usd = request(FROM, TO, "USD", operations());
        assertThat(usd).hasStatusOk().bodyJson().extractingPath("$.dataBody.currency").isEqualTo("USD");
        assertThat(usd).bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(3));
    }

    @Test
    void rejectsTheWholeObservationAboveTheBudgetAfterApplyingCurrency() {
        // 100건 모두 같은 승인 시각이다. 한도를 넘겨도 커서나 일부 결과를 발행하지 않는다.
        for (int offset = 1; offset <= 100; offset++) {
            insert(offset, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null);
        }
        var atLimit = request(FROM, TO, null, operations());
        assertThat(atLimit).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().hasSize(100);
        insert(101, PaymentStatus.DONE, FROM, CurrencyCode.USD, null, null);

        assertError(request(FROM, TO, null, operations()), 409, "PAYMENT_022");
        var krw = request(FROM, TO, "KRW", operations());
        assertThat(krw).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().hasSize(100);
        var usd = request(FROM, TO, "USD", operations());
        assertThat(usd).hasStatusOk().bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(101));
    }

    @Test
    void emptyObservationCanChangeWhenAnotherTransactionCommitsAnOlderApproval() {
        try (var readers = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                insert(1, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null);
                var beforeCommit = CompletableFuture.supplyAsync(() -> request(FROM, TO, "KRW", operations()), readers)
                    .orTimeout(10, TimeUnit.SECONDS).join();
                assertThat(beforeCommit).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().isEmpty();
            });
        }
        var next = request(FROM, TO, "KRW", operations());
        assertThat(next).hasStatusOk().bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(1));
    }

    @Test
    void recoveringAnExistingUnknownPaymentChangesAnAlreadyObservedApprovalWindow() {
        Instant end = FROM.plusSeconds(60);
        Instant approvedAt = end.minusNanos(1_000);
        Instant startedAt = FROM.minusSeconds(1);
        insert(1, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null);
        insert(3, PaymentStatus.DONE, FROM, CurrencyCode.USD, null, null);
        long paymentId = BASE + RECOVERED_APPROVAL;
        Payment unknown = transactions.execute(status -> payments.save(
            Payment.ready(paymentId, paymentId + 500, 42, Money.of(100, CurrencyCode.KRW), "합성 승인")
                .startApproval("fixture-recovery-key", "00000000-0000-4000-8000-000000000010", startedAt)
                .markUnknown(PaymentUnknownReason.TIMEOUT)));
        assertThat(unknown.status()).isEqualTo(PaymentStatus.UNKNOWN);

        var before = request(FROM, end, "KRW", operations());
        assertThat(before).hasStatusOk().bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(1));
        assertThat(Instant.parse(body(before).at("/dataBody/observedAt").asString())).isAfter(end);
        var usdBefore = request(FROM, end, "USD", operations());
        assertThat(usdBefore).hasStatusOk().bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray().containsExactly(id(3));

        var approved = new PaymentApproval(unknown.paymentKey(), PaymentMethod.CARD, null, approvedAt, "DONE", unknown.amount(), null);
        recovery.finish(unknown, new PgInquiryQueryResult.Approved(approved), Instant.now());

        var after = request(FROM, end, "KRW", operations());
        assertThat(after).hasStatusOk().bodyJson().extractingPath(REFERENCES + "[*].paymentId").asArray()
            .containsExactly(id(1), id(RECOVERED_APPROVAL));
        assertThat(after).bodyJson().extractingPath(REFERENCES + "[1].approvedAt").isEqualTo(approvedAt.toString());
        assertThat(after).bodyJson().extractingPath(REFERENCES + "[1].orderId").isEqualTo(orderId(RECOVERED_APPROVAL));
        assertThat(payments.findById(paymentId)).hasValueSatisfying(payment -> {
            assertThat(payment.status()).isEqualTo(PaymentStatus.DONE);
            assertThat(payment.approvalStartedAt()).isEqualTo(startedAt);
            assertThat(payment.orderSynced()).isFalse();
        });
        var usdAfter = request(FROM, end, "USD", operations());
        assertThat(usdAfter).hasStatusOk();
        assertThat(body(usdAfter).at("/dataBody/references")).isEqualTo(body(usdBefore).at("/dataBody/references"));
    }

    @Test
    void rejectsInvalidPeriodsAndOnlyPermitsTheOperationsServiceToken() {
        assertError(request(FROM, TO, null, null), 401, "SECURITY_007");
        String admin = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        assertError(request(FROM, TO, null, admin), 401, "SECURITY_007");
        assertError(request(FROM, TO, null, TestServiceTokens.bearer("order-service", "payment-service")), 403, "SECURITY_005");
        assertError(request(FROM, FROM, null, operations()), 400, "PAYMENT_131");
        assertError(request(FROM.minusNanos(1_000), TO, null, operations()), 400, "PAYMENT_131");
        assertError(request(FROM.plusNanos(1), TO, null, operations()), 400, "PAYMENT_131");
        assertError(request(FROM, TO, "JPY", operations()), 400, "PAYMENT_198");
        assertError(request(FROM, TO, "", operations()), 400, "PAYMENT_198");
        var repeatedCurrency = mvc.get().uri(PATH).param("from", FROM.toString()).param("to", TO.toString())
            .param("currency", "KRW", "USD").header(HttpHeaders.AUTHORIZATION, operations()).exchange();
        assertError(repeatedCurrency, 400, "PAYMENT_198");
        var repeatedPeriod = mvc.get().uri(PATH).param("from", FROM.toString(), FROM.plusSeconds(1).toString()).param("to", TO.toString())
            .header(HttpHeaders.AUTHORIZATION, operations()).exchange();
        assertError(repeatedPeriod, 400, "PAYMENT_198");
        assertError(mvc.get().uri(PATH).param("to", TO.toString())
            .header(HttpHeaders.AUTHORIZATION, operations()).exchange(), 400, "PAYMENT_118");
        assertError(mvc.get().uri(PATH).param("from", FROM.toString()).param("to", "not-a-date")
            .header(HttpHeaders.AUTHORIZATION, operations()).exchange(), 400, "PAYMENT_121");
    }

    @Test
    void rejectsTheEntireObservationForAReferenceOutsideItsScope() {
        doReturn(List.of(new PaymentApprovedReferenceQueryResult(BASE + 1, BASE + 501, FROM, CurrencyCode.KRW),
            new PaymentApprovedReferenceQueryResult(BASE + 2, BASE + 502, FROM, CurrencyCode.USD))).when(queryPort).findReferences(any(), eq(101));

        assertError(request(FROM, TO, "KRW", operations()), 500, "PAYMENT_023");
    }

    @Test
    void translatesActualPostgresQueryTimeoutWithoutReturningAnEmptyObservation() throws Exception {
        try (var readers = Executors.newSingleThreadExecutor(); var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table payment.payment in access exclusive mode");
                var unavailable = CompletableFuture.supplyAsync(() -> request(FROM, TO, null, operations()), readers)
                    .orTimeout(10, TimeUnit.SECONDS).join();
                assertError(unavailable, 503, "PAYMENT_024");
            } finally {
                blocker.rollback();
            }
        }
        assertThat(request(FROM, TO, null, operations())).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().isEmpty();
    }

    private void insert(int offset, PaymentStatus status, Instant approvedAt, CurrencyCode currency, String failureCode, String abortReason) {
        long paymentId = BASE + offset;
        long orderId = paymentId + 500;
        boolean late = failureCode != null || abortReason != null;
        jdbc.update("""
            insert into payment.payment (id, order_id, active_order_id, member_id, pg_order_id, gateway, total_amount, total_currency, order_name,
                status, payment_key, method, approved_at, approval_started_at, failure_code, abort_reason, order_synced, created_at, updated_at, version)
            values (?, ?, ?, 42, ?, 'TOSS', 100, ?, '합성 승인', ?, ?, 'CARD', ?, ?, ?, ?, false, current_timestamp, current_timestamp, 0)
            """, paymentId, orderId, late ? null : orderId, "fixture-order-" + offset, currency.name(), status.name(), "fixture-key-" + offset,
            Timestamp.from(approvedAt), Timestamp.from(approvedAt.minusSeconds(1)), failureCode, abortReason);
    }

    private MvcTestResult request(Instant from, Instant to, String currency, String authorization) {
        var request = mvc.get().uri(PATH).param("from", from.toString()).param("to", to.toString());
        if (currency != null) {
            request.param("currency", currency);
        }
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private JsonNode body(MvcTestResult result) {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private static void assertError(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private static String id(int offset) {
        return Long.toString(BASE + offset);
    }

    private static String orderId(int offset) {
        return Long.toString(BASE + offset + 500);
    }

    private static String operations() {
        return TestServiceTokens.bearer("operations-service", "payment-service");
    }
}
