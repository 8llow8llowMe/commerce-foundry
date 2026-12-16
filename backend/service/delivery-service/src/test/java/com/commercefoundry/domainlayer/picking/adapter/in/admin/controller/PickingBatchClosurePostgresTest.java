package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.picking.adapter.out.persistence.PickingBatchRepositoryAdapter;
import com.commercefoundry.domainlayer.picking.application.port.out.OrderPickingSnapshotQueryPort;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import com.commercefoundry.domainlayer.shipment.adapter.out.persistence.ShipmentRepositoryAdapter;
import com.commercefoundry.domainlayer.shipment.application.port.out.OrderShipmentCommandPort;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.DeliveryRepositoryPostgres;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 출고 묶음 닫기(#742)가 같은 묶음의 검수 · 닫기, 같은 주문의 새 묶음 생성과 겹칠 때를 MockMvc 요청과 공유 PostgreSQL 의 독립 트랜잭션으로 재현한다.
 * 주문 서비스 응답과 주문 아이디는 합성이다.
 *
 * <p>쓰기 경합 장벽({@code PickingBatchConcurrencyPostgresTest} 와 같은 방식): 두 요청이 묶음을 같은 버전으로 읽고 저장 진입에서 멈춘 것(서로 다른 PID)을
 * 확인하고, 선행만 머리 행을 써서 커밋 직전에 세운 뒤, 후행을 풀어 후행 PID 가 선행 트랜잭션 아이디({@code backend_xid}) 잠금을 기다리는 것({@code pg_locks})을
 * 확인하고 선행을 커밋한다 — 후행의 버전 비교 UPDATE 는 0행이 되어 {@code DELIVERY_037} 이다. 후행 트랜잭션의 5초 타임아웃 안에 선행을 풀어야 하므로
 * 장벽의 기다림은 모두 4초 이하다.
 * 컨텍스트를 그 시험과 같이 쓰도록 빈 대체 구성을 맞춘다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class PickingBatchClosurePostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = DeliveryRepositoryPostgres.instance();

    private static final long RECREATED_ORDER_ID = 74281;
    private static final long CLOSE_WINS_ORDER_ID = 74282;
    private static final long CHECK_WINS_ORDER_ID = 74283;
    private static final long DOUBLE_CLOSE_ORDER_ID = 74284;
    private static final long ROLLBACK_ORDER_ID = 74285;
    private static final long BULK_FIRST_ORDER_ID = 74286;
    private static final long BULK_SECOND_ORDER_ID = 74287;
    private static final List<Long> SYNTHETIC_ORDER_IDS = LongStream.rangeClosed(74281, 74299).boxed().toList();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private OrderPickingSnapshotQueryPort snapshots;

    @MockitoBean
    private OrderShipmentCommandPort orderShipment;

    @MockitoSpyBean
    private PickingBatchRepositoryAdapter repository;

    @MockitoSpyBean
    private ShipmentRepositoryAdapter shipments;

    @AfterEach
    void removeCommittedFixtures() {
        var named = new NamedParameterJdbcTemplate(jdbc);
        Map<String, ?> orders = Map.of("ids", SYNTHETIC_ORDER_IDS);
        List<Long> batchIds = named.queryForList("select distinct batch_id from delivery.picking_order where order_id in (:ids)", orders, Long.class);
        if (!batchIds.isEmpty()) {
            Map<String, ?> batches = Map.of("ids", batchIds);
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                for (String table : List.of("picking_check", "picking_item", "picking_order")) {
                    named.update("delete from delivery." + table + " where batch_id in (:ids)", batches);
                }
                named.update("delete from delivery.picking_batch where id in (:ids)", batches);
            });
            assertThat(named.queryForObject("select count(*) from delivery.picking_batch where id in (:ids)", batches, Long.class)).isZero();
        }
        for (String table : List.of("picking_check", "picking_item", "picking_order")) {
            assertThat(named.queryForObject("select count(*) from delivery." + table + " where order_id in (:ids)", orders, Long.class))
                .as("정리 커밋 뒤 %s의 합성 주문 행", table).isZero();
        }
    }

    /**
     * 커밋 전 닫기는 다른 트랜잭션에 보이지 않는다 — 같은 주문의 생성은 점유를 보고 041 이다(기다리지 않는다). 커밋 뒤에는 새 스냅숏으로 새 묶음이 점유하고
     * 옛 검수 기록을 가져오지 않는다. 닫힌 묶음의 상세는 검수 기록을 그대로 보여 준다.
     */
    @Test
    void closeKeepsTheOrderHeldUntilCommitThenReleasesItToANewBatch() throws Exception {
        long orderId = RECREATED_ORDER_ID;
        givenSnapshot(orderId, 2);
        long closedBatchId = createdId(create(orderId));
        assertInspection(check(closedBatchId, orderId, 2), true);
        var race = new WriteRace(1);
        doAnswer(race::write).when(repository).close(any(PickingBatch.class));

        MvcTestResult closed;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var closing = executor.submit(() -> close(closedBatchId));
            try {
                Writer closer = race.awaitEntered().getFirst();
                closer.mayWrite().countDown();
                assertThat(closer.written().await(4, TimeUnit.SECONDS)).as("닫기 저장").isTrue();
                assertThat(holdingBatch(orderId)).as("커밋 전 점유").isEqualTo(closedBatchId);

                givenSnapshot(orderId, 3);
                var held = create(orderId);
                assertThat(held).hasStatus(409);
                assertThat(held).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_041");
            } finally {
                race.releaseAll();
            }
            closed = closing.get(15, TimeUnit.SECONDS);
        }

        assertThat(closed).hasStatusOk();
        assertThat(closed).bodyJson().extractingPath("$.dataBody.orders[0].holding").isEqualTo(false);
        var recreated = create(orderId);
        long newBatchId = createdId(recreated);
        assertThat(recreated).bodyJson().extractingPath("$.dataBody.totalQuantity").isEqualTo(3);
        assertThat(recreated).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(0);
        assertThat(recreated).bodyJson().extractingPath("$.dataBody.orders[0].holding").isEqualTo(true);
        assertThat(holdingBatch(orderId)).isEqualTo(newBatchId);
        var old = detail(closedBatchId);
        assertThat(old).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(1);
        assertThat(old).bodyJson().extractingPath("$.dataBody.totalQuantity").isEqualTo(2);
        assertThat(race.calls()).isEqualTo(1);
    }

    @Test
    void closeThatCommitsFirstMakesTheWaitingCheckConflictAndItsRetryClosed() throws Exception {
        long orderId = CLOSE_WINS_ORDER_ID;
        givenSnapshot(orderId, 2);
        long batchId = createdId(create(orderId));
        long originalVersion = versionOf(batchId);
        var race = new WriteRace(2);
        doAnswer(race::write).when(repository).close(any(PickingBatch.class));
        doAnswer(race::write).when(repository).addCheck(any(PickingBatch.class));

        MvcTestResult closed;
        MvcTestResult checked;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var closing = executor.submit(() -> close(batchId));
            var checking = executor.submit(() -> check(batchId, orderId, 2));
            try {
                race.awaitEntered();
                race.stage(race.writer("close"), race.writer("addCheck"));
            } finally {
                race.releaseAll();
            }
            closed = closing.get(15, TimeUnit.SECONDS);
            checked = checking.get(15, TimeUnit.SECONDS);
        }

        assertThat(closed).hasStatusOk();
        assertCode(checked, 409, "DELIVERY_037");
        assertCode(check(batchId, orderId, 2), 409, "DELIVERY_043");
        assertThat(closedAt(batchId)).isNotNull();
        assertThat(versionOf(batchId)).isEqualTo(originalVersion + 1);
        assertThat(checkCount(batchId)).isZero();
        assertThat(holders(orderId)).isEmpty();
    }

    @Test
    void checkThatCommitsFirstMakesTheWaitingCloseConflictAndTheBatchStaysOpen() throws Exception {
        long orderId = CHECK_WINS_ORDER_ID;
        givenSnapshot(orderId, 2);
        long batchId = createdId(create(orderId));
        long originalVersion = versionOf(batchId);
        var race = new WriteRace(2);
        doAnswer(race::write).when(repository).close(any(PickingBatch.class));
        doAnswer(race::write).when(repository).addCheck(any(PickingBatch.class));

        MvcTestResult closed;
        MvcTestResult checked;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var closing = executor.submit(() -> close(batchId));
            var checking = executor.submit(() -> check(batchId, orderId, 2));
            try {
                race.awaitEntered();
                race.stage(race.writer("addCheck"), race.writer("close"));
            } finally {
                race.releaseAll();
            }
            closed = closing.get(15, TimeUnit.SECONDS);
            checked = checking.get(15, TimeUnit.SECONDS);
        }

        assertInspection(checked, true);
        assertCode(closed, 409, "DELIVERY_037");
        assertThat(closedAt(batchId)).as("진 닫기는 아무것도 저장하지 않았다").isNull();
        assertThat(versionOf(batchId)).isEqualTo(originalVersion + 1);
        assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        assertThat(detail(batchId)).bodyJson().extractingPath("$.dataBody.orders[0].holding").isEqualTo(true);

        var retried = close(batchId);
        assertThat(retried).hasStatusOk();
        assertThat(retried).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(true);
        assertThat(holders(orderId)).isEmpty();
        assertThat(checkCount(batchId)).isEqualTo(1);
    }

    @Test
    void concurrentClosesCommitOnceAndClosingAgainAnswersTheFirstClosure() throws Exception {
        long orderId = DOUBLE_CLOSE_ORDER_ID;
        givenSnapshot(orderId, 2);
        long batchId = createdId(create(orderId));
        long originalVersion = versionOf(batchId);
        var race = new WriteRace(2);
        doAnswer(race::write).when(repository).close(any(PickingBatch.class));

        List<MvcTestResult> results;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> close(batchId));
            var second = executor.submit(() -> close(batchId));
            try {
                List<Writer> writers = race.awaitEntered();
                race.stage(writers.get(0), writers.get(1));
            } finally {
                race.releaseAll();
            }
            results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }

        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
        MvcTestResult winner = results.stream().filter(result -> result.getResponse().getStatus() == 200).findFirst().orElseThrow();
        assertCode(results.stream().filter(result -> result != winner).findFirst().orElseThrow(), 409, "DELIVERY_037");
        assertThat(versionOf(batchId)).isEqualTo(originalVersion + 1);

        var again = close(batchId);
        assertThat(again).hasStatusOk();
        assertThat(again.getResponse().getContentAsString()).as("처음 닫은 시각 · 버전 그대로").isEqualTo(winner.getResponse().getContentAsString());
        assertThat(versionOf(batchId)).isEqualTo(originalVersion + 1);
        assertThat(race.calls()).as("다시 닫기는 저장하지 않는다").isEqualTo(2);
    }

    @Test
    void failureAfterTheReleaseRollsBackTheClosureAndKeepsTheHold() {
        long orderId = ROLLBACK_ORDER_ID;
        givenSnapshot(orderId, 2);
        long batchId = createdId(create(orderId));
        long originalVersion = versionOf(batchId);
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(jdbc.queryForObject("select count(*) from delivery.picking_order where batch_id = ? and open_order_id is not null", Long.class,
                batchId)).as("같은 트랜잭션에서 점유를 풀었다").isZero();
            throw new IllegalStateException("synthetic failure after the release");
        }).when(repository).close(any(PickingBatch.class));

        assertThat(close(batchId)).hasStatus(500);

        assertThat(closedAt(batchId)).isNull();
        assertThat(versionOf(batchId)).isEqualTo(originalVersion);
        assertThat(holdingBatch(orderId)).isEqualTo(batchId);
        assertInspection(check(batchId, orderId, 2), true);
    }

    /** 일괄 검수는 주문마다 따로 커밋한다 — 둘째 주문을 읽기 직전에 다른 요청이 묶음을 닫으면 첫 주문의 기록은 남고 요청은 043 으로 끝난다. */
    @Test
    void closeBetweenBulkItemsKeepsTheCommittedCheckAndEndsTheRequestClosed() throws Exception {
        givenSnapshots(BULK_FIRST_ORDER_ID, BULK_SECOND_ORDER_ID);
        long batchId = createdId(create(BULK_FIRST_ORDER_ID, BULK_SECOND_ORDER_ID));
        var loads = new AtomicInteger();
        var closed = new AtomicReference<MvcTestResult>();

        MvcTestResult bulk;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            doAnswer(call -> {
                // 1: 요청 검증 상세, 2: 첫 주문 검수, 3: 둘째 주문 검수 — 셋째 읽기 직전에 닫기를 끝까지 커밋한다
                if (call.<Long>getArgument(0) == batchId && loads.incrementAndGet() == 3) {
                    closed.set(executor.submit(() -> close(batchId)).get(4, TimeUnit.SECONDS));
                }
                return call.callRealMethod();
            }).when(repository).findById(anyLong());
            bulk = post(PickingBatchAdminController.PATH + "/%d/checks".formatted(batchId), """
                {"items":[{"orderId":"%d","check":{"quantities":{"10":2}}},{"orderId":"%d","check":{"quantities":{"10":2}}}]}
                """.formatted(BULK_FIRST_ORDER_ID, BULK_SECOND_ORDER_ID));
        }

        assertThat(loads.get()).as("일괄 검수 도중 닫기").isGreaterThanOrEqualTo(3);
        assertThat(closed.get()).hasStatusOk();
        assertCode(bulk, 409, "DELIVERY_043");
        assertThat(jdbc.queryForList("select order_id from delivery.picking_check where batch_id = ?", Long.class, batchId))
            .containsExactly(BULK_FIRST_ORDER_ID);
        assertThat(closedAt(batchId)).isNotNull();
        assertThat(holders(BULK_FIRST_ORDER_ID, BULK_SECOND_ORDER_ID)).isEmpty();
    }

    private long holdingBatch(long orderId) {
        return jdbc.queryForObject("select batch_id from delivery.picking_order where open_order_id = ?", Long.class, orderId);
    }

    private List<Long> holders(long... orderIds) {
        return new NamedParameterJdbcTemplate(jdbc).queryForList("select batch_id from delivery.picking_order where open_order_id in (:ids)",
            Map.of("ids", Arrays.stream(orderIds).boxed().toList()), Long.class);
    }

    private OffsetDateTime closedAt(long batchId) {
        return jdbc.queryForObject("select closed_at from delivery.picking_batch where id = ?", OffsetDateTime.class, batchId);
    }

    private long versionOf(long batchId) {
        return jdbc.queryForObject("select version from delivery.picking_batch where id = ?", Long.class, batchId);
    }

    private long checkCount(long batchId) {
        return jdbc.queryForObject("select count(*) from delivery.picking_check where batch_id = ?", Long.class, batchId);
    }

    private void givenSnapshot(long orderId, long quantity) {
        given(snapshots.findAll(List.of(orderId)))
            .willReturn(List.of(new PickingSnapshot(orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, quantity, false)))));
    }

    private void givenSnapshots(long... orderIds) {
        given(snapshots.findAll(Arrays.stream(orderIds).boxed().toList())).willReturn(Arrays.stream(orderIds)
            .mapToObj(orderId -> new PickingSnapshot(orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)))).toList());
    }

    private static long createdId(MvcTestResult result) {
        assertThat(result).hasStatus(201);
        String location = result.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith(PickingBatchAdminController.PATH + "/");
        return Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
    }

    private MvcTestResult create(long... orderIds) {
        String ids = Arrays.stream(orderIds).mapToObj(orderId -> "\"" + orderId + "\"").collect(Collectors.joining(","));
        return post(PickingBatchAdminController.PATH, "{\"orderIds\":[" + ids + "]}");
    }

    private MvcTestResult detail(long batchId) {
        return mvc.get().uri(PickingBatchAdminController.PATH + "/{id}", batchId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult check(long batchId, long orderId, int quantity) {
        return post(PickingBatchAdminController.PATH + "/%d/orders/%d/checks".formatted(batchId, orderId), """
            {"quantities":{"10":%d}}
            """.formatted(quantity));
    }

    private MvcTestResult close(long batchId) {
        return mvc.post().uri(PickingBatchAdminController.PATH + "/{id}/closure", batchId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult post(String path, String body) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer()).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String bearer() {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.MANAGER).tokenValue();
    }

    private static void assertInspection(MvcTestResult result, boolean complete) {
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(complete);
    }

    private static void assertCode(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    /** 저장 진입 장벽에 멈춘 쓰기 하나 — 어댑터 메서드 이름과 요청 트랜잭션의 PostgreSQL PID. */
    private record Writer(String method, int pid, CountDownLatch mayWrite, CountDownLatch written, CountDownLatch mayFinish) {

        void release() {
            mayWrite.countDown();
            mayFinish.countDown();
        }
    }

    /** 쓰기 경합 장벽. 처음 {@code barriered} 번의 저장 호출만 멈추고, 그 뒤 호출은 그대로 저장한다. */
    private final class WriteRace {
        private final AtomicInteger calls = new AtomicInteger();
        private final int barriered;
        private final CountDownLatch entered;
        private final List<Writer> writers = new CopyOnWriteArrayList<>();

        WriteRace(int barriered) {
            this.barriered = barriered;
            this.entered = new CountDownLatch(barriered);
        }

        Object write(InvocationOnMock call) throws Throwable {
            if (calls.incrementAndGet() > barriered) {
                return call.callRealMethod();
            }
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            Writer writer = new Writer(call.getMethod().getName(), jdbc.queryForObject("select pg_backend_pid()", Integer.class), new CountDownLatch(1),
                new CountDownLatch(1), new CountDownLatch(1));
            writers.add(writer);
            entered.countDown();
            await(writer.mayWrite());
            Object saved = call.callRealMethod();
            writer.written().countDown();
            await(writer.mayFinish());
            return saved;
        }

        int calls() {
            return calls.get();
        }

        /** 장벽 수만큼의 쓰기가 묶음을 읽고 저장 진입에 도착했다 — 서로 다른 PostgreSQL 연결이다. 도착 순서대로 돌려준다. */
        List<Writer> awaitEntered() throws InterruptedException {
            assertThat(entered.await(4, TimeUnit.SECONDS)).as("저장 진입에 도착한 쓰기: %s", writers).isTrue();
            assertThat(writers).extracting(Writer::pid).doesNotHaveDuplicates();
            return List.copyOf(writers);
        }

        Writer writer(String method) {
            return writers.stream().filter(writer -> writer.method().equals(method)).findFirst().orElseThrow();
        }

        /** 선행만 저장해 커밋 직전에 세우고, 후행이 선행 트랜잭션을 기다리는 것을 본 뒤 선행을 커밋한다. */
        void stage(Writer leader, Writer trailer) throws InterruptedException {
            leader.mayWrite().countDown();
            assertThat(leader.written().await(4, TimeUnit.SECONDS)).as("선행 저장").isTrue();
            trailer.release();
            awaitLockWait(trailer.pid(), leader.pid());
            leader.mayFinish().countDown();
        }

        /** 장벽에 걸린 요청을 모두 푼다 — 단언이 실패해도 요청 스레드가 남지 않게 한다. */
        void releaseAll() {
            writers.forEach(Writer::release);
        }

        private static void await(CountDownLatch latch) throws InterruptedException {
            assertThat(latch.await(4, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** {@code waiterPid} 가 {@code holderPid} 의 트랜잭션 아이디({@code backend_xid}) ShareLock 을 기다린다(머리 행 버전 비교 UPDATE) — 짧게 폴링한다. */
    private void awaitLockWait(int waiterPid, int holderPid) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.queryForObject("""
                select count(*) from pg_locks l join pg_stat_activity a on a.pid = l.pid
                 where l.pid = ? and l.locktype = 'transactionid' and l.mode = 'ShareLock' and not l.granted and a.wait_event_type = 'Lock'
                   and l.transactionid = (select holder.backend_xid from pg_stat_activity holder where holder.pid = ?)
                """, Long.class, waiterPid, holderPid);
            if (waiting != null && waiting == 1) {
                return;
            }
            Thread.sleep(20);
        }
        fail("PID %d 가 PID %d 의 트랜잭션 잠금을 기다리지 않는다", waiterPid, holderPid);
    }
}
