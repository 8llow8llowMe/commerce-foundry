package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.out.client.PaymentCancelClientAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.PaymentCancelClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelVoidInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentExternalRefundInternalResponseSupport;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 PostgreSQL에서 결정 HTTP 계약과 트랜잭션 롤백을 검증한다. '환불 없음' 수동 확정(#795)은 실제 Feign · 서비스 인증 · 응답 분류로 payment 대역까지 보낸다. */
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ClaimAdminDecisionPostgresTest extends ClaimAdminDecisionWebIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<VoidRequest> REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> RESPONSE = new AtomicReference<>();
    /** 응답 상태 — 기본 200. 4xx 봉투를 돌려줄 때만 바꾼다(#795). */
    private static final AtomicInteger RESPONSE_STATUS = new AtomicInteger(200);
    /** true 면 상태 · 길이를 보낸 뒤 본문 절반만 쓰고 닫는다 — payment 는 처리했지만 order 가 판정 본문을 잃은 경우다(#795). */
    private static final AtomicBoolean CUT_RESPONSE = new AtomicBoolean();
    private static final HttpServer PAYMENT_SERVER = startPaymentServer();

    @Autowired PaymentCancelClient paymentClient;
    @Autowired PaymentCancelInternalResponseSupport cancellationResponses;
    @Autowired PaymentCancelVoidInternalResponseSupport voidResponses;
    @Autowired PaymentExternalRefundInternalResponseSupport externalRefundResponses;

    @DynamicPropertySource
    static void paymentServiceUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.paymentCancelClient.url", () -> "http://127.0.0.1:" + PAYMENT_SERVER.getAddress().getPort());
    }

    @AfterAll
    static void stopPaymentServer() {
        PAYMENT_SERVER.stop(0);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void ownerRetriesVoidOverHttpAndRejectsCancellationAfterSealedConfirmation(CapturedOutput output) {
        var order = paidOrder();
        long orderId = order.id();
        long claimId = rejectedRefundFrom(order, OrderStatus.PREPARING);
        long paymentId = paymentIdOf(orderId);
        long expectedVersion = version(orderId);
        var claimBefore = claim(orderId);
        long orderVersionBefore = orderVersion(orderId);
        long historyBefore = historyCount(orderId);
        // 기존 접수 스텁은 유지하고 A4 판정만 실제 Feign·서비스 인증·응답 분류에 연결한다.
        var adapter = new PaymentCancelClientAdapter(paymentClient, cancellationResponses, voidResponses, externalRefundResponses);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return adapter.confirmNoRefund(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3));
        }).when(paymentCancelPort).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());

        try {
            RESPONSE.set(voidResponse(paymentId, claimId, "UNCONFIRMED", "PG_UNAVAILABLE", false));
            assertThat(rejectCancellation(claimId, expectedVersion, MemberRole.MANAGER)).hasStatus(403);
            assertThat(rejectCancellation(claimId, expectedVersion, MemberRole.STAFF)).hasStatus(403);
            assertThat(REQUESTS).isEmpty();

            var unavailable = rejectCancellation(claimId, expectedVersion, MemberRole.OWNER);
            assertThat(unavailable).hasStatus(503);
            assertThat(unavailable).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_054");
            assertThat(REQUESTS).hasSize(1);
            assertThat(claim(orderId)).isEqualTo(claimBefore);
            assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore);
            assertThat(orderStatus(orderId)).isEqualTo("CANCEL_REQUESTED");
            assertThat(decisionCount(claimId)).isZero();
            assertThat(historyCount(orderId)).isEqualTo(historyBefore);

            RESPONSE.set(voidResponse(paymentId, claimId, "NO_REFUND_CONFIRMED", "PG_REJECTED", true));
            var rejected = rejectCancellation(claimId, expectedVersion, MemberRole.OWNER);
            assertThat(rejected).hasStatus(200);
            assertThat(rejected).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
            assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(REJECTION_REASON);
            assertThat(new String(rejected.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)).doesNotContain("PG_REJECTED", "decidedBy");
            assertRejectionConflict(rejectCancellation(claimId, expectedVersion, MemberRole.OWNER), "ORDER_037");

            assertThat(claim(orderId)).containsEntry("status", "REJECTED");
            assertThat(version(orderId)).isEqualTo(expectedVersion + 1);
            assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore + 1);
            assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
            assertThat(historyCount(orderId)).isEqualTo(historyBefore + 1);
            assertThat(jdbc.queryForList("select kind, decided_by_member_id, reason from orders.claim_decision where claim_id = ?", claimId))
                .singleElement().satisfies(decision -> assertThat(decision).containsEntry("kind", "CANCELLATION_REJECTION")
                    .containsEntry("decided_by_member_id", 1L).containsEntry("reason", REJECTION_REASON));

            String expectedPath = "/internal/v1/payments/" + paymentId + "/cancellations/" + claimId + "/void";
            JsonNode expectedBody = JSON.readTree("""
                {"orderId":%d,"amount":%d,"currency":"KRW"}
                """.formatted(orderId, order.quote().totalAmount().amount()));
            assertThat(REQUESTS).hasSize(2).allSatisfy(request -> {
                assertThat(request.method()).isEqualTo("POST");
                assertThat(request.path()).isEqualTo(expectedPath);
                assertThat(request.body()).isEqualTo(expectedBody);
                assertThat(request.idempotencyKey()).isNull();
                assertThat(request.authorizations().size()).isEqualTo(1);
                String bearer = request.authorizations().getFirst();
                assertThat(bearer.startsWith("Bearer ")).isTrue();
                var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                    .decode(bearer.substring("Bearer ".length()));
                assertThat(jwt.getClaimAsString("iss")).isEqualTo("order-service");
                assertThat(jwt.getAudience()).containsExactly("payment-service");
            });
            verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
            neverRecordsExternalRefund();
            verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());

            assertCommittedRejectionReads(orderId, claimId, output);
            String action = "action=CLAIM_CANCELLATION_REJECT";
            String target = " target=claim:" + claimId + " result=";
            String audit = action + " actorMemberId=1" + target;
            assertThat(output.getAll().lines().filter(line -> line.contains(action) && line.contains(target))
                .map(line -> line.substring(line.indexOf(action))).toList()).containsExactly(audit + "FAILURE", audit + "SUCCESS", audit + "FAILURE");
        } finally {
            REQUESTS.clear();
            RESPONSE.set(null);
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void ownerConfirmsNoRefundOverHttpAndRetriesWithSameMemoAfterLostResponse(CapturedOutput output) {
        manualNoRefundEnabled();
        var order = paidOrder();
        long orderId = order.id();
        long claimId = rejectedRefundFrom(order, OrderStatus.PREPARING);
        long paymentId = paymentIdOf(orderId);
        long expectedVersion = version(orderId);
        var claimBefore = claim(orderId);
        long orderVersionBefore = orderVersion(orderId);
        long historyBefore = historyCount(orderId);
        // 수동 봉인만 실제 Feign · 서비스 인증 · 응답 분류에 연결한다
        var adapter = new PaymentCancelClientAdapter(paymentClient, cancellationResponses, voidResponses, externalRefundResponses);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return adapter.confirmNoRefundManually(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3), call.getArgument(4),
                call.getArgument(5), call.getArgument(6));
        }).when(paymentCancelPort).confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());

        try {
            // 1) payment 가 이 클레임의 기록과 요청이 다르다고 거절(409 PAYMENT_019) — 근거 충돌로 단정하지 않는 업무 안내 409 ORDER_079
            RESPONSE_STATUS.set(409);
            RESPONSE.set("{\"dataHeader\":{\"success\":false,\"resultCode\":\"PAYMENT_019\",\"resultMessage\":\"x\",\"fieldErrors\":null},\"dataBody\":null}");
            var conflict = confirmNoRefund(claimId, expectedVersion, MemberRole.OWNER);
            assertThat(conflict).hasStatus(409);
            assertThat(conflict).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_079");
            assertThat(conflict).bodyJson().extractingPath("$.dataHeader.resultMessage").asString().contains("처음 확정한 대표가 같은 메모로")
                .doesNotContain("PAYMENT_019", "근거 충돌");
            assertNothingRecorded(orderId, claimId, claimBefore, orderVersionBefore, historyBefore);

            // 2) payment 는 봉인했지만 응답이 중간에 끊겼다 — 결과를 모르니 503 ORDER_080 이고 아무것도 기록하지 않는다
            RESPONSE_STATUS.set(200);
            RESPONSE.set(voidResponse(paymentId, claimId, "NO_REFUND_CONFIRMED", "MANUAL_CONFIRMATION", true));
            CUT_RESPONSE.set(true);
            var lost = confirmNoRefund(claimId, expectedVersion, MemberRole.OWNER);
            assertThat(lost).hasStatus(503);
            assertThat(lost).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_080");
            assertNothingRecorded(orderId, claimId, claimBefore, orderVersionBefore, historyBefore);

            // 3) 같은 화면 · 같은 메모로 다시 보낸다 — payment 가 같은 확정을 돌려주고 거절이 한 번 기록된다
            CUT_RESPONSE.set(false);
            var confirmed = confirmNoRefund(claimId, expectedVersion, MemberRole.OWNER);
            assertThat(confirmed).hasStatus(200);
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(NO_REFUND_MEMO);
            assertThat(new String(confirmed.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8))
                .doesNotContain("MANUAL_CONFIRMATION", "decidedBy", "PAYMENT_019");
            assertThat(claim(orderId)).containsEntry("status", "REJECTED").containsEntry("decision_reason", NO_REFUND_MEMO);
            assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
            assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore + 1);
            assertThat(historyCount(orderId)).isEqualTo(historyBefore + 1);
            // 결정 이력 종류는 일반 취소 거절과 같다 — 실제 PostgreSQL 의 kind check 를 그대로 통과한다(DDL 변경 없음)
            assertThat(jdbc.queryForList("select kind, decided_by_member_id, reason from orders.claim_decision where claim_id = ?", claimId))
                .singleElement().satisfies(decision -> assertThat(decision).containsEntry("kind", "CANCELLATION_REJECTION")
                    .containsEntry("decided_by_member_id", 1L).containsEntry("reason", NO_REFUND_MEMO));

            String expectedPath = "/internal/v1/payments/" + paymentId + "/cancellations/" + claimId + "/manual-no-refund";
            assertThat(REQUESTS).hasSize(3).allSatisfy(request -> {
                assertThat(request.method()).isEqualTo("POST");
                assertThat(request.path()).isEqualTo(expectedPath);
                assertThat(request.idempotencyKey()).isNull();
                assertThat(request.body().path("orderId").asLong()).isEqualTo(orderId);
                assertThat(request.body().path("amount").asLong()).isEqualTo(order.quote().totalAmount().amount());
                assertThat(request.body().path("currency").asString()).isEqualTo("KRW");
                assertThat(request.body().path("actorId").asLong()).as("실행자는 JWT 의 관리자 아이디다").isEqualTo(1L);
                assertThat(request.body().path("source").asString()).isEqualTo("PG_CONSOLE");
                assertThat(request.body().path("memo").asString()).as("메모는 다듬지 않는다").isEqualTo(NO_REFUND_MEMO);
                assertThat(request.body().has("claimId")).as("claimId 는 경로에만 싣는다").isFalse();
                var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
                    .decode(request.authorizations().getFirst().substring("Bearer ".length()));
                assertThat(jwt.getAudience()).containsExactly("payment-service");
            });
            // payment 는 같은 클레임의 재호출을 최초 근거와 정확히 대조한다 — 재요청 본문은 바이트까지 같다
            assertThat(REQUESTS).extracting(VoidRequest::rawBody).allSatisfy(raw -> assertThat(raw).isEqualTo(REQUESTS.getFirst().rawBody()));
            verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
            verify(paymentCancelPort, times(3)).confirmNoRefundManually(paymentId, orderId, claimId, order.quote().totalAmount(), 1L,
                ManualNoRefundSource.PG_CONSOLE, NO_REFUND_MEMO);
            neverRecordsExternalRefund();
            verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());

            String action = "action=CLAIM_NO_REFUND_CONFIRM";
            String target = " target=claim:" + claimId + " result=";
            String audit = action + " actorMemberId=1" + target;
            assertThat(output.getAll().lines().filter(line -> line.contains(action) && line.contains(target))
                .map(line -> line.substring(line.indexOf(action))).toList()).containsExactly(audit + "FAILURE", audit + "FAILURE", audit + "SUCCESS");
            assertThat(output.getAll()).as("메모 원문은 로그 · 감사에 남기지 않는다").doesNotContain(NO_REFUND_MEMO_FRAGMENT);
        } finally {
            REQUESTS.clear();
            RESPONSE.set(null);
            RESPONSE_STATUS.set(200);
            CUT_RESPONSE.set(false);
        }
    }

    private void assertNothingRecorded(long orderId, long claimId, java.util.Map<String, Object> claimBefore, long orderVersionBefore, long historyBefore) {
        assertThat(claim(orderId)).isEqualTo(claimBefore);
        assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore);
        assertThat(orderStatus(orderId)).isEqualTo("CANCEL_REQUESTED");
        assertThat(decisionCount(claimId)).isZero();
        assertThat(historyCount(orderId)).isEqualTo(historyBefore);
    }

    private void assertCommittedRejectionReads(long orderId, long claimId, CapturedOutput output) {
        var storedClaim = claim(orderId);
        var storedOrder = jdbc.queryForMap("select * from orders.orders where id = ?", orderId);
        var storedDecisions = jdbc.queryForList("select * from orders.claim_decision where claim_id = ? order by id", claimId);
        var storedHistories = jdbc.queryForList("select * from orders.order_status_history where order_id = ? order by id", orderId);
        Instant decidedAt = jdbc.queryForObject("select decided_at from orders.claim_decision where claim_id = ?", (row, index) -> row.getTimestamp(1).toInstant(),
            claimId);
        Instant changedAt = jdbc.queryForObject("select created_at from orders.order_status_history where id = ?",
            (row, index) -> row.getTimestamp(1).toInstant(), storedHistories.getLast().get("id"));
        int requestsBeforeRead = REQUESTS.size();
        clearInvocations(paymentCancelPort, stockRestorationPort);

        // 실행자와 다른 ORDER_READ 운영자가 쓰기 응답 없이 커밋된 결과를 다시 확인한다.
        long readerId = 7L;
        String authorization = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(readerId, MemberRole.STAFF).tokenValue();
        var claimRead = mvc.get().uri("/api/v1/admin/claims/{claimId}", claimId).header(HttpHeaders.AUTHORIZATION, authorization).exchange();
        assertThat(claimRead).hasStatus(200);
        JsonNode detail = JSON.readTree(claimRead.getResponse().getContentAsByteArray()).path("dataBody");
        assertThat(detail.path("claimId").stringValue()).isEqualTo(Long.toString(claimId));
        assertThat(detail.path("orderId").stringValue()).isEqualTo(Long.toString(orderId));
        assertThat(detail.at("/status/code").stringValue()).isEqualTo("REJECTED");
        assertThat(detail.at("/recovery/version").longValue()).isEqualTo(((Number) storedClaim.get("version")).longValue());
        assertThat(detail.at("/recovery/cancellationRejectable").booleanValue()).isFalse();
        assertThat(detail.at("/recovery/lastDecision/reason").stringValue()).isEqualTo(REJECTION_REASON);
        assertThat(Instant.parse(detail.at("/recovery/lastDecision/decidedAt").stringValue())).isEqualTo(decidedAt);
        assertThat(detail.path("decisionHistory").size()).isEqualTo(1);
        assertThat(detail.at("/decisionHistory/0/kind").stringValue()).isEqualTo("CANCELLATION_REJECTION");
        assertThat(detail.at("/decisionHistory/0/reason").stringValue()).isEqualTo(REJECTION_REASON);
        assertThat(Instant.parse(detail.at("/decisionHistory/0/decidedAt").stringValue())).isEqualTo(decidedAt);
        assertThat(detail.toString()).doesNotContain("decidedBy", "previousFailureCode", "PAYMENT_019", "PG_REJECTED", "MANUAL_CONFIRMATION", "sealed");

        var orderRead = mvc.get().uri("/api/v1/admin/orders/{orderId}", orderId).header(HttpHeaders.AUTHORIZATION, authorization).exchange();
        assertThat(orderRead).hasStatus(200);
        JsonNode order = JSON.readTree(orderRead.getResponse().getContentAsByteArray()).path("dataBody");
        assertThat(order.path("orderId").stringValue()).isEqualTo(Long.toString(orderId));
        assertThat(order.at("/status/code").stringValue()).isEqualTo("PREPARING");
        assertThat(order.path("histories").size()).isEqualTo(storedHistories.size());
        JsonNode history = order.path("histories").path(storedHistories.size() - 1);
        assertThat(history.at("/fromStatus/code").stringValue()).isEqualTo("CANCEL_REQUESTED");
        assertThat(history.at("/toStatus/code").stringValue()).isEqualTo("PREPARING");
        assertThat(history.at("/changedBy/code").stringValue()).isEqualTo("ADMIN");
        assertThat(history.path("changedById").stringValue()).isEqualTo("1");
        assertThat(history.path("reason").stringValue()).isEqualTo(REJECTION_REASON);
        assertThat(Instant.parse(history.path("changedAt").stringValue())).isEqualTo(changedAt);

        assertThat(output.getAll().lines()
            .filter(line -> line.contains("action=CLAIM_VIEW") && line.contains(" target=claim:" + claimId + " ")
                || line.contains("action=ORDER_VIEW") && line.contains(" target=order:" + orderId + " "))
            .map(line -> line.substring(line.indexOf("action="))).toList())
            .containsExactly("action=CLAIM_VIEW actorMemberId=7 target=claim:" + claimId + " result=SUCCESS",
                "action=ORDER_VIEW actorMemberId=7 target=order:" + orderId + " result=SUCCESS");
        assertThat(claim(orderId)).isEqualTo(storedClaim);
        assertThat(jdbc.queryForMap("select * from orders.orders where id = ?", orderId)).isEqualTo(storedOrder);
        assertThat(jdbc.queryForList("select * from orders.claim_decision where claim_id = ? order by id", claimId)).isEqualTo(storedDecisions);
        assertThat(jdbc.queryForList("select * from orders.order_status_history where order_id = ? order by id", orderId)).isEqualTo(storedHistories);
        assertThat(REQUESTS).hasSize(requestsBeforeRead);
        verifyNoInteractions(paymentCancelPort, stockRestorationPort);
    }

    private static String voidResponse(long paymentId, long claimId, String outcome, String reason, boolean sealed) {
        return """
            {"dataHeader":{"success":true},"dataBody":{"paymentId":"%d","claimId":"%d","outcome":"%s","reason":"%s","sealed":%s}}
            """.formatted(paymentId, claimId, outcome, reason, sealed);
    }

    private static HttpServer startPaymentServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    byte[] raw = exchange.getRequestBody().readAllBytes();
                    REQUESTS.add(new VoidRequest(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), JSON.readTree(raw), raw,
                        exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                        List.copyOf(exchange.getRequestHeaders().getOrDefault("Authorization", List.of()))));
                    String response = RESPONSE.get();
                    if (response == null) {
                        exchange.sendResponseHeaders(500, -1);
                        return;
                    }
                    byte[] body = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(RESPONSE_STATUS.get(), body.length);
                    if (CUT_RESPONSE.get()) {
                        // 약속한 길이보다 덜 쓰고 닫는다 — 판정 본문이 잘려 order 는 결과를 모른다. 상태는 이미 갔으니 클라이언트가 POST 를 다시 보내지 않는다(요청 수로 본다)
                        exchange.getResponseBody().write(body, 0, body.length / 2);
                        exchange.getResponseBody().flush();
                        return;
                    }
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record VoidRequest(String method, String path, JsonNode body, byte[] rawBody, String idempotencyKey, List<String> authorizations) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }
}
