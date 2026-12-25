package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentCancelRepository;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.ManualRefundReconciliationInfo.Candidate;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Limit;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 외부 확인 환불 기록 계약(#693)을 PostgreSQL 로 돌린다 — 결제 행 {@code PESSIMISTIC_WRITE} 줄 서기 · 엄격 INSERT · 낙관 락 · status check 6값(스냅숏).
 * 여기에만 있는 시험: 서로 다른 결제가 같은 claimId 를 동시에 INSERT 하면 유니크 인덱스 대기 뒤 한쪽이 409 {@code PAYMENT_012} 다
 * (H2 는 미커밋 키 대기 동작이 달라 두지 않는다).
 */
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentCancelExternalRefundPostgresTest$SqlCapture"
})
class PaymentCancelExternalRefundPostgresTest extends PaymentCancelExternalRefundContract {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<Status> CANDIDATE_STATUSES = List.of(Status.EXTERNAL_PG_REFUNDED, Status.OFF_PG_REFUNDED);
    private static final long OTHER_PAYMENT = PAYMENT_ID + 1;
    private static final String OTHER_PAYMENT_KEY = "tgen_20261021000000wxyzQRST";

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");

    @MockitoSpyBean PaymentRepositoryAdapter paymentWrites;
    @MockitoSpyBean PaymentCancelRepository candidateQueries;

    @Test
    void sameClaimInsertedByTwoPaymentsAtOnceLeavesOneRowAndOne012() throws Exception {
        save(done());
        save(ready(OTHER_PAYMENT, ORDER_ID + 1).startApproval(OTHER_PAYMENT_KEY, "6a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", STARTED_AT)
            .approve(approval(OTHER_PAYMENT_KEY, krw(129_000))));
        pgRefundedOutside(AMOUNT);
        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        // 첫 기록(PAYMENT_ID)은 INSERT 를 flush 한 뒤 결제 상태 저장에서 멈춘다 — 커밋 전이라 두 번째 기록은 행을 보지 못하고 같은 키로 INSERT 하다 대기한다
        willAnswer(call -> {
            Payment payment = call.getArgument(0);
            if (payment.id() == PAYMENT_ID && payment.status() == PaymentStatus.PARTIAL_CANCELED) {
                firstInserted.countDown();
                releaseFirst.await(10, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).given(paymentWrites).save(any());

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> record(42, Channel.PG));
            assertThat(firstInserted.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> {
                try {
                    externalRefunds.recordExternalRefund(OTHER_PAYMENT, ORDER_ID + 1, 42, AMOUNT, CurrencyCode.KRW, Channel.PG, null);
                    return null;
                } catch (PaymentException refused) {
                    return refused.getErrorCode();
                }
            });
            // 두 번째 기록이 유니크 키(첫 기록의 미커밋 행)에서 잠금 대기에 들어간 것을 확인한 뒤 첫 기록을 커밋한다
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (lockWaiters() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(lockWaiters()).as("두 번째 INSERT 가 잠금 대기 중").isPositive();
            releaseFirst.countDown();

            assertThat(first.get(15, TimeUnit.SECONDS).outcome()).isEqualTo("RECORDED");
            assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT);
        } finally {
            releaseFirst.countDown();
        }
        assertThat(cancellations.findByClaimId(42).orElseThrow().paymentId()).isEqualTo(PAYMENT_ID);
        assertThat(statusOf(42)).isEqualTo(Status.EXTERNAL_PG_REFUNDED);
        assertThat(cancellations.findByPaymentId(OTHER_PAYMENT)).isEmpty();
    }

    @Test
    void measuresCandidateUpperAndBoundedPagesOnPostgres() {
        seedCandidateLedger();
        System.out.println("refund reconciliation PG " + jdbc.queryForObject("show server_version", String.class)
            + " payment_cancel=100000 eligible=1000 payment_auto_cancel=10003");
        var first = SqlCapture.whileRunning(() -> {
            var page = reconciliation.candidates(0, null, 100);
            assertThat(page.upperClaimId()).isEqualTo(10_000L);
            assertThat(page.nextAfterClaimId()).isEqualTo(1_000L);
            assertThat(page.items()).extracting(Candidate::claimId).containsExactlyElementsOf(expectedIds(1));
        });
        assertThat(first).hasSize(2);
        assertThat(first.getFirst()).contains("max(", "not exists");
        explain("initial upper", first.getFirst());
        explainPage("first page", first.getLast(), 0, 10_000, 101);

        // 이 시험은 이미 기록된 원장을 읽기만 한다. 늦게 나타난 원장 행도 합성 입력으로만 넣는다.
        jdbc.update("""
            insert into payment.payment_cancel (claim_id, created_at, updated_at, amount, currency, payment_id, status, version)
            values (100010, now(), now(), 100, 'KRW', ?, 'OFF_PG_REFUNDED', 0)
            """, PAYMENT_ID);
        var resumed = SqlCapture.whileRunning(() -> {
            var page = reconciliation.candidates(8_000L, 10_000L, 100);
            assertThat(page.upperClaimId()).isEqualTo(10_000L);
            assertThat(page.nextAfterClaimId()).isEqualTo(9_000L);
            assertThat(page.items()).extracting(Candidate::claimId).containsExactlyElementsOf(expectedIds(801));
        });
        assertThat(resumed).containsExactly(first.getLast());
        var resumedPlan = explainPage("continuation", resumed.getFirst(), 8_000, 10_000, 101);
        var rangeScan = resumedPlan.path("Plan").findParents("Index Name").stream()
            .filter(node -> node.path("Index Name").asString().equals("payment_cancel_pkey")).findFirst().orElseThrow();
        assertThat(rangeScan.path("Index Cond").asString().replace("'", "").replace("::bigint", ""))
            .contains("claim_id > 8000)", "claim_id <= 10000)");

        var last = SqlCapture.whileRunning(() -> {
            var page = reconciliation.candidates(9_000L, 10_000L, 100);
            assertThat(page.upperClaimId()).isEqualTo(10_000L);
            assertThat(page.nextAfterClaimId()).isNull();
            assertThat(page.items()).extracting(Candidate::claimId).containsExactlyElementsOf(expectedIds(901));
        });
        assertThat(last).containsExactly(first.getLast());
        explainPage("last page", last.getFirst(), 9_000, 10_000, 100);

        jdbc.update("update payment.payment_cancel set status = 'SUCCEEDED' where status <> 'SUCCEEDED'");
        jdbc.execute("analyze payment.payment_cancel");
        var empty = SqlCapture.whileRunning(() -> {
            var page = reconciliation.candidates(0, null, 100);
            assertThat(page.upperClaimId()).isZero();
            assertThat(page.items()).isEmpty();
            assertThat(page.nextAfterClaimId()).isNull();
        });
        assertThat(empty).containsExactly(first.getFirst());
        verify(candidateQueries, times(2)).findManualRefundUpperClaimId(CANDIDATE_STATUSES);
        explain("no eligible candidate", empty.getFirst());

        jdbc.update("update payment.payment_cancel set status = 'OFF_PG_REFUNDED' where claim_id > 90000");
        jdbc.execute("analyze payment.payment_cancel");
        var dense = SqlCapture.whileRunning(() -> {
            var page = reconciliation.candidates(90_000, 100_010L, 100);
            assertThat(page.nextAfterClaimId()).isEqualTo(90_100L);
            assertThat(page.items()).extracting(Candidate::claimId)
                .containsExactlyElementsOf(LongStream.rangeClosed(90_001, 90_100).boxed().toList());
        });
        assertThat(dense).containsExactly(first.getLast());
        explainPage("dense continuation", dense.getFirst(), 90_000, 100_010, 101);
    }

    private void seedCandidateLedger() {
        jdbc.update("""
            insert into payment.payment_cancel (claim_id, created_at, updated_at, amount, currency, payment_id, status, version)
            select id, now(), now(), 100, 'KRW', ?, case
                when id <= 10020 and id % 20 = 0 then 'EXTERNAL_PG_REFUNDED'
                when id = 505 or (id <= 10020 and id % 10 = 0) then 'OFF_PG_REFUNDED'
                else 'SUCCEEDED' end, 0
            from generate_series(1, 100000) ids(id)
            """, PAYMENT_ID);
        jdbc.update("""
            insert into payment.payment_auto_cancel
                (payment_id, created_at, updated_at, amount, attempts, claim_id, currency, next_attempt_at, pg_key, state, version)
            select id, now(), now(), 100, 0, id, 'KRW', now(), 'synthetic', 'PENDING', 0
            from (select generate_series(100011, 110010) as id union all values (505), (10010), (10020)) auto_claims
            """);
        jdbc.execute("analyze payment.payment_cancel, payment.payment_auto_cancel");
    }

    private static List<Long> expectedIds(int first) {
        return LongStream.range(first, first + 100).map(index -> index * 10).boxed().toList();
    }

    private JsonNode explain(String sample, String sql, Object... bounds) {
        var bindings = new ArrayList<Object>(CANDIDATE_STATUSES.stream().map(Status::name).toList());
        bindings.addAll(List.of(bounds));
        assertThat(sql.chars().filter(character -> character == '?').count()).isEqualTo(bindings.size());
        var plan = JSON.readTree(jdbc.queryForObject("explain (analyze, buffers, format json) " + sql,
            String.class, bindings.toArray())).get(0);
        assertThat(plan.has("Execution Time")).isTrue();
        assertThat(plan.path("Plan").has("Shared Hit Blocks")).isTrue();
        System.out.println("refund reconciliation " + sample + " SQL=" + sql + " bindings=" + bindings);
        System.out.println(plan.toPrettyString());
        return plan;
    }

    private JsonNode explainPage(String sample, String sql, long after, long upper, int rows) {
        // SQL의 LIMIT 자리에 저장소가 받은 값을 사용한다. 응답을 100건으로 자른 뒤에는 이 값이 보이지 않는다.
        var limit = ArgumentCaptor.forClass(Limit.class);
        verify(candidateQueries).findManualRefundCandidates(eq(CANDIDATE_STATUSES), eq(after), eq(upper), limit.capture());
        assertThat(limit.getValue().max()).isEqualTo(101);
        assertThat(sql).contains("fetch first ? rows only");
        var explain = explain(sample, sql, after, upper, limit.getValue().max());
        var plan = explain.path("Plan");
        assertThat(plan.path("Node Type").asString()).isEqualTo("Limit");
        assertThat(plan.path("Actual Rows").asInt()).isEqualTo(rows);
        return explain;
    }

    public static final class SqlCapture implements StatementInspector {
        private static final ThreadLocal<List<String>> CAPTURED = new ThreadLocal<>();

        static List<String> whileRunning(Runnable action) {
            var statements = new ArrayList<String>();
            CAPTURED.set(statements);
            try {
                action.run();
                return statements;
            } finally {
                CAPTURED.remove();
            }
        }

        @Override
        public String inspect(String sql) {
            var statements = CAPTURED.get();
            if (statements != null) {
                statements.add(sql);
            }
            return sql;
        }
    }

    private int lockWaiters() {
        Integer waiting = jdbc.queryForObject(
            "select count(*)::int from pg_stat_activity where wait_event_type = 'Lock' and query ilike '%payment_cancel%'", Integer.class);
        return waiting == null ? 0 : waiting;
    }
}
