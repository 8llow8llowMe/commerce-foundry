package com.commercefoundry.domainlayer.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;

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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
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
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.payment.PaymentApprovedCohortPostgresTest$CohortSql"})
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
    private static final int PAGE_SIZE = 500;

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

    /** 저장소가 실제로 보낸 승인 참조 SQL. MockMvc 는 시험 스레드에서 돈다. */
    public static class CohortSql implements StatementInspector {
        private static final ThreadLocal<String> LAST = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            if (sql.contains("approved_at")) {
                LAST.set(sql);
            }
            return sql;
        }
    }

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from payment.outbox where event_type = ? and aggregate_id = ?",
            PaymentApprovedMessage.EVENT_TYPE, orderId(RECOVERED_APPROVAL));
        jdbc.update("delete from payment.payment where id between ? and ?", BASE, BASE + 100_000);
        CohortSql.LAST.remove();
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
        assertThat(body(before).at("/dataBody").propertyNames())
            .containsExactlyInAnyOrder("from", "to", "currency", "observedAt", "references", "next");
        assertThat(before).bodyJson().extractingPath("$.dataBody.next").isNull();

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
    void readsEveryReferenceOnceThroughTheCursorEvenWhenApprovalTimesAreEqual() {
        // 승인 시각은 셋뿐이라 두 번의 쪽 경계가 모두 같은 시각 안에 걸린다. 결제 아이디 순서와 승인 시각 순서도 다르다.
        insertApprovals(1, 1_203, FROM, 3);
        var expected = IntStream.of(0, 1, 2).boxed()
            .flatMap(second -> IntStream.rangeClosed(1, 1_203).filter(n -> n % 3 == second).mapToObj(PaymentApprovedCohortPostgresTest::id)).toList();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        var pages = readAll(() -> { });

        assertThat(pages).extracting(List::size).containsExactly(PAGE_SIZE, PAGE_SIZE, 203);
        assertThat(statistics.getPrepareStatementCount()).as("쪽마다 SELECT 하나다").isEqualTo(3);
        assertThat(paymentIds(pages)).isEqualTo(expected);

        // 취소는 승인 집합과 순서를 바꾸지 않는다.
        jdbc.update("update payment.payment set status = case when id % 2 = 0 then 'CANCELED' else 'PARTIAL_CANCELED' end where id between ? and ?",
            BASE + 1, BASE + 900);
        assertThat(readAll(() -> { })).isEqualTo(pages);
    }

    @Test
    void returnsACursorOnlyWhenAnotherReferenceFollowsTheFullPage() {
        insertApprovals(1, 500, FROM, 1);
        assertThat(readAll(() -> { })).extracting(List::size).containsExactly(500);

        insertApprovals(501, 501, FROM, 1);
        var first = request(FROM, TO, null, operations());
        assertThat(first).hasStatusOk().bodyJson().extractingPath("$.dataBody.next").asMap()
            .containsOnly(entry("approvedAt", FROM.toString()), entry("paymentId", id(500)));
        assertThat(paymentIds(readAll(() -> { }))).hasSize(501).endsWith(id(500), id(501));

        insertApprovals(502, 1_000, FROM, 1);
        assertThat(readAll(() -> { })).extracting(List::size).containsExactly(500, 500);
    }

    /** 쪽마다 읽기 시점이 달라 이 누락은 순회 안에서 드러나지 않는다. operations 가 전체를 두 번 읽어 비교하는 이유다. */
    @Test
    void anApprovalCommittedBeforeTheCursorIsMissedUntilTheNextTraversal() {
        insertApprovals(1, 600, FROM.plusSeconds(1), 1);

        var interrupted = readAll(() -> insert(601, PaymentStatus.DONE, FROM, CurrencyCode.KRW, null, null));

        assertThat(paymentIds(interrupted)).hasSize(600).doesNotContain(id(601));
        assertThat(paymentIds(readAll(() -> { }))).hasSize(601).startsWith(id(601));
    }

    @Test
    void rejectsCursorsOutsideTheRequestedScope() {
        String at = FROM.toString();
        assertError(continued(at, null), 400, "PAYMENT_136");
        assertError(continued(null, id(1)), 400, "PAYMENT_136");
        assertError(continued(at, "0"), 400, "PAYMENT_136");
        assertError(continued(FROM.plusNanos(1).toString(), id(1)), 400, "PAYMENT_136");
        assertError(continued(FROM.minusNanos(1_000).toString(), id(1)), 400, "PAYMENT_136");
        assertError(continued(TO.toString(), id(1)), 400, "PAYMENT_136");
        assertError(continued(at, "not-an-id"), 400, "PAYMENT_198");
        assertError(continued("not-a-date", id(1)), 400, "PAYMENT_198");
        assertError(period().param("afterApprovedAt", at, at).param("afterPaymentId", id(1)).exchange(), 400, "PAYMENT_198");
        assertError(period().param("afterApprovedAt", at).param("afterPaymentId", id(1), id(2)).exchange(), 400, "PAYMENT_198");
        verifyNoInteractions(queryPort);
        assertThat(continued(TO.minusNanos(1_000).toString(), id(1))).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().isEmpty();
    }

    /** 승인 시각 인덱스가 없어 한 쪽마다 테이블을 훑는다. 시간은 합격 기준이 아니라 기록이다. */
    @Test
    void measuresOnePageAmongApprovalsOutsideThePeriod() {
        insertApprovals(1, 1_000, FROM, 1);
        insertApprovals(1_001, 21_000, FROM.minus(40, ChronoUnit.DAYS), 1);
        jdbc.execute("analyze payment.payment");
        assertThat(continued(FROM.toString(), id(500))).hasStatusOk().bodyJson().extractingPath(REFERENCES).asArray().hasSize(500);

        var from = Timestamp.from(FROM);
        String plan = jdbc.queryForObject("explain (analyze, format json) " + CohortSql.LAST.get(), String.class,
            from, Timestamp.from(TO), "DONE", "PARTIAL_CANCELED", "CANCELED", "CANCELED", from, from, BASE + 500, PAGE_SIZE + 1);

        // 인자 순서가 어긋나면 행 수가 맞지 않는다.
        assertThat(json.readTree(plan).at("/0/Plan/Actual Rows").asLong()).as(plan).isEqualTo(500);
        System.out.println("#362 결제 승인 한 쪽 rows=500 table=21000 executionTimeMs=" + json.readTree(plan).at("/0/Execution Time").asDouble());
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
            new PaymentApprovedReferenceQueryResult(BASE + 2, BASE + 502, FROM, CurrencyCode.USD))).when(queryPort).findReferences(any(), eq(PAGE_SIZE + 1));

        assertError(request(FROM, TO, "KRW", operations()), 500, "PAYMENT_023");
        // 같은 승인 시각에서 커서보다 뒤가 아닌 행이 섞였다.
        assertError(continued(FROM.toString(), id(1)), 500, "PAYMENT_023");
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

    /** {@code firstOffset..lastOffset} 의 승인을 한 문장으로 넣는다. 승인 시각은 {@code times} 개의 초를 번갈아 쓴다. */
    private void insertApprovals(int firstOffset, int lastOffset, Instant approvedAt, int times) {
        jdbc.update("""
            insert into payment.payment (id, order_id, active_order_id, member_id, pg_order_id, gateway, total_amount, total_currency, order_name,
                status, payment_key, method, approved_at, approval_started_at, order_synced, created_at, updated_at, version)
            select ? + n, ? + n + 500, ? + n + 500, 42, 'fixture-order-' || n, 'TOSS', 100, 'KRW', '합성 승인', 'DONE', 'fixture-key-' || n, 'CARD',
                ?::timestamptz + (n % ?) * interval '1 second', ?, false, current_timestamp, current_timestamp, 0
            from generate_series(?, ?) n
            """, BASE, BASE, BASE, Timestamp.from(approvedAt), times, Timestamp.from(approvedAt.minusSeconds(1)), firstOffset, lastOffset);
    }

    /** 첫 쪽부터 {@code next} 가 없을 때까지 받은 커서를 그대로 돌려보내며 읽는다. */
    private List<List<JsonNode>> readAll(Runnable afterFirstPage) {
        List<List<JsonNode>> pages = new ArrayList<>();
        var request = period();
        while (true) {
            var result = request.exchange();
            assertThat(result).hasStatusOk();
            var page = body(result).path("dataBody");
            pages.add(page.path("references").valueStream().toList());
            var next = page.path("next");
            if (next.isNull()) {
                return pages;
            }
            if (pages.size() == 1) {
                afterFirstPage.run();
            }
            request = period().param("afterApprovedAt", next.path("approvedAt").stringValue()).param("afterPaymentId", next.path("paymentId").stringValue());
        }
    }

    private static List<String> paymentIds(List<List<JsonNode>> pages) {
        return pages.stream().flatMap(List::stream).map(reference -> reference.path("paymentId").stringValue()).toList();
    }

    private MvcTestResult continued(String afterApprovedAt, String afterPaymentId) {
        var request = period();
        if (afterApprovedAt != null) {
            request.param("afterApprovedAt", afterApprovedAt);
        }
        if (afterPaymentId != null) {
            request.param("afterPaymentId", afterPaymentId);
        }
        return request.exchange();
    }

    private MockMvcTester.MockMvcRequestBuilder period() {
        return mvc.get().uri(PATH).param("from", FROM.toString()).param("to", TO.toString()).header(HttpHeaders.AUTHORIZATION, operations());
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
