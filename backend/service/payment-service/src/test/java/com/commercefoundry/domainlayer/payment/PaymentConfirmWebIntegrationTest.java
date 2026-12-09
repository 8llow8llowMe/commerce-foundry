package com.commercefoundry.domainlayer.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentGatewayPort;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentRecoveryProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.global.properties.PaymentRecoveryProperties;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결제 준비 → 승인을 실제 컨텍스트 · PostgreSQL · 가짜 토스 · 가짜 order-service(WireMock)로 끝까지 돌린다 ({@code payment-guide.md} §11 — UNKNOWN · 중복 승인 경로).
 * 트랜잭션 경계(IN_PROGRESS 커밋 → PG → 결과 커밋) · 버전 충돌 · 유니크 키는 목으로 검증되지 않아 여기서 본다.
 * Docker 없는 로컬은 건너뛰고 CI 는 Docker 가 없으면 실패한다 ({@link EnabledWithDockerOrOnCi}). 값은 모두 테스트 전용이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=payment",
    // 운영 결제 게이트는 기본 닫힘이다 — 흐름을 보려고 연다
    "payment.enabled=true"
})
class PaymentConfirmWebIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");

    private static final String CONFIRM_PATH = "/v1/payments/confirm";
    private static final int TOSS_READ_TIMEOUT_MILLIS = 1_500;
    private static final long AMOUNT = 129_000;
    private static final AtomicLong ORDER_IDS = new AtomicLong(4_611_686_018_427_400_000L);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static WireMockServer toss;
    private static WireMockServer order;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PaymentGatewayPort gateway;

    @Autowired
    private PaymentRecoveryProcessor recoveryProcessor;

    @Autowired
    private PaymentRecoveryProperties recoveryProperties;

    @BeforeAll
    static void startServers() {
        toss = new WireMockServer(wireMockConfig().dynamicPort());
        toss.start();
        order = new WireMockServer(wireMockConfig().dynamicPort());
        order.start();
    }

    @AfterAll
    static void stopServers() {
        toss.stop();
        order.stop();
    }

    /** 공급자는 컨텍스트를 만들 때 불린다 — @BeforeAll 에서 띄운 서버 주소를 읽는다. */
    @DynamicPropertySource
    static void remoteProperties(DynamicPropertyRegistry registry) {
        registry.add("toss.base-url", () -> toss.baseUrl());
        registry.add("toss.secret-key", () -> "test_sk_dummyIntegrationOnly0001");
        registry.add("spring.cloud.openfeign.client.config.toss-payments.read-timeout", () -> TOSS_READ_TIMEOUT_MILLIS);
        registry.add("spring.cloud.openfeign.client.config.orderPaymentSummaryClient.url", () -> order.baseUrl());
    }

    @BeforeEach
    void reset() {
        toss.resetAll();
        order.resetAll();
    }

    private static String bearer() {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.CUSTOMER).tokenValue();
    }

    /** 결제 대기 주문 하나를 order-service 스텁에 올리고 아이디를 돌려준다. */
    private static long pendingOrder() {
        return pendingOrder(AMOUNT, CurrencyCode.KRW);
    }

    private static long pendingOrder(long amount, CurrencyCode currency) {
        long orderId = ORDER_IDS.incrementAndGet();
        stubPendingOrder(orderId, amount, currency, futurePaymentDue());
        return orderId;
    }

    private static Instant futurePaymentDue() {
        return Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
    }

    private static void stubPendingOrder(long orderId, long amount, CurrencyCode currency, Instant dueAt) {
        stubPendingOrder(orderId, orderId, amount, currency, dueAt);
    }

    private static void stubPendingOrder(long requestedOrderId, long responseOrderId, long amount, CurrencyCode currency, Instant dueAt) {
        String body = """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"orderId":"%d","memberId":"%d","status":"PENDING_PAYMENT","totalAmount":{"amount":%d,"currency":"%s"},
               "orderName":"테스트 저고리 외 1건","paymentDueAt":"%s"}}
            """.formatted(responseOrderId, TestTokens.MEMBER_ID, amount, currency, dueAt);
        order.stubFor(get(urlPathEqualTo("/internal/v1/orders/" + requestedOrderId + "/payment-summary"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body)));
    }

    /** 결제 준비 → 201. pgOrderId 를 돌려준다. */
    private String prepare(long orderId) {
        MvcTestResult result = requestPrepare(orderId);
        assertThat(result).hasStatus(201);
        return body(result).path("dataBody").path("pgOrderId").asString();
    }

    private MvcTestResult requestPrepare(long orderId) {
        return mvc.post().uri("/api/v1/payments").header(HttpHeaders.AUTHORIZATION, bearer())
            .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + orderId + "\"}").exchange();
    }

    private MvcTestResult confirm(UUID key, String pgOrderId, String paymentKey) {
        return confirm(key, pgOrderId, paymentKey, AMOUNT, CurrencyCode.KRW);
    }

    private MvcTestResult confirm(UUID key, String pgOrderId, String paymentKey, long amount, CurrencyCode currency) {
        String body = """
            {"paymentKey":"%s","pgOrderId":"%s","amount":{"amount":%d,"currency":"%s"}}
            """.formatted(paymentKey, pgOrderId, amount, currency);
        return mvc.post().uri("/api/v1/payments/confirm").header(HttpHeaders.AUTHORIZATION, bearer())
            .header("Idempotency-Key", key.toString()).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static JsonNode body(MvcTestResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (java.io.UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String statusOf(MvcTestResult result) {
        return body(result).path("dataBody").path("status").path("code").asString();
    }

    private static String codeOf(MvcTestResult result) {
        return body(result).path("dataHeader").path("resultCode").asString();
    }

    private long versionOf(String pgOrderId) {
        return jdbcTemplate.queryForObject("select version from payment.payment where pg_order_id = ?", Long.class, pgOrderId);
    }

    private String dbStatusOf(String pgOrderId) {
        return jdbcTemplate.queryForObject("select status from payment.payment where pg_order_id = ?", String.class, pgOrderId);
    }

    /** 결제 시도의 주문으로 쌓인 payment-approved outbox 행 수 (#308) — 키(aggregate_id)가 주문 아이디다. */
    private long approvedEventsOf(String pgOrderId) {
        return jdbcTemplate.queryForObject("""
            select count(*) from payment.outbox o join payment.payment p on o.aggregate_id = cast(p.order_id as varchar)
             where p.pg_order_id = ? and o.event_type = 'payment-approved'
            """, Long.class, pgOrderId);
    }

    private static String paymentKey(String pgOrderId) {
        return "tgen_it_" + pgOrderId;
    }

    private static ResponseDefinitionBuilder tossDone(String pgOrderId) {
        return tossJson(200, """
            {"paymentKey":"%s","orderId":"%s","orderName":"테스트","currency":"KRW","method":"카드","totalAmount":%d,"balanceAmount":%d,
             "status":"DONE","requestedAt":"2026-10-21T10:00:00+09:00","approvedAt":"2026-10-21T10:00:03+09:00","easyPay":null,"failure":null}
            """.formatted(paymentKey(pgOrderId), pgOrderId, AMOUNT, AMOUNT));
    }

    private static ResponseDefinitionBuilder tossJson(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    @Test
    @DisplayName("수동 무환불 봉인 응답 유실 뒤 같은 키를 재확인하되 현재 다른 환불 대기는 봉인을 다시 확정하지 않는다")
    void manualNoRefundRecoveryPreservesCommittedSealAndRechecksCurrentLedger() {
        long paymentId = ORDER_IDS.incrementAndGet();
        long orderId = ORDER_IDS.incrementAndGet();
        long claimId = ORDER_IDS.incrementAndGet();
        long otherClaimId = ORDER_IDS.incrementAndGet();
        jdbcTemplate.update("""
            insert into payment.payment (id, created_at, updated_at, active_order_id, approved_at, gateway, member_id, method,
                order_id, order_name, order_synced, payment_key, pg_order_id, status, total_amount, total_currency, version)
            values (?, now(), now(), ?, now(), 'TOSS', ?, 'VIRTUAL_ACCOUNT', ?, '합성 주문', true, ?, ?, 'DONE', ?, 'KRW', 0)
            """, paymentId, orderId, TestTokens.MEMBER_ID, orderId, "synthetic-vbank-" + paymentId, "seal-order-" + orderId, AMOUNT);
        var originalPayment = jdbcTemplate.queryForMap("select * from payment.payment where id = ?", paymentId);
        String path = "/internal/v1/payments/" + paymentId + "/cancellations/" + claimId;
        String decision = """
            {"orderId":"%d","amount":10000,"currency":"KRW"}
            """.formatted(orderId);
        String manual = """
            {"orderId":"%d","amount":10000,"currency":"KRW","actorId":"71","source":"PG_CONSOLE","memo":"합성 확인 메모"}
            """.formatted(orderId);
        String token = TestServiceTokens.bearer("order-service", "payment-service");

        // 수신하지 못한 첫 응답을 흉내 낸다. 실제 MVC 요청은 끝까지 실행해 DB 커밋을 관측한다.
        noRefundRequest(path + "/manual-no-refund", token, manual);
        String sealRow = "select * from payment.payment_cancel where claim_id = ?";
        String evidenceRow = "select * from payment.payment_manual_no_refund_evidence where claim_id = ?";
        var originalSeal = jdbcTemplate.queryForMap(sealRow, claimId);
        var originalEvidence = jdbcTemplate.queryForMap(evidenceRow, claimId);
        assertThat(originalSeal).containsEntry("status", "VOIDED").containsEntry("payment_id", paymentId).containsEntry("amount", 10_000L);
        assertThat(originalEvidence).containsEntry("actor_id", 71L).containsEntry("source", "PG_CONSOLE")
            .containsEntry("memo", "합성 확인 메모");

        assertNoRefundDecision(noRefundRequest(path + "/void", token, decision), paymentId, claimId, "UNCONFIRMED", "PG_CHECK_UNSUPPORTED");
        assertNoRefundDecision(noRefundRequest(path + "/manual-no-refund", token, manual), paymentId, claimId, "NO_REFUND_CONFIRMED", "MANUAL_CONFIRMATION");
        assertThat(jdbcTemplate.queryForMap(sealRow, claimId)).isEqualTo(originalSeal);
        assertThat(jdbcTemplate.queryForMap(evidenceRow, claimId)).isEqualTo(originalEvidence);

        var cancellation = mvc.post().uri("/internal/v1/payments/{paymentId}/cancellations", paymentId)
            .header(HttpHeaders.AUTHORIZATION, token).header("Idempotency-Key", Long.toString(claimId))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"claimId":"%d","amount":10000,"currency":"KRW"}
                """.formatted(claimId)).exchange();
        assertThat(cancellation).hasStatus(409);
        assertThat(codeOf(cancellation)).isEqualTo("PAYMENT_016");

        // 별도 클레임의 환불 준비가 커밋된 경우를 픽스처로 재현한다.
        jdbcTemplate.update("""
            insert into payment.payment_cancel (claim_id, payment_id, amount, currency, status, created_at, updated_at, version)
            values (?, ?, 10000, 'KRW', 'PENDING', now(), now(), 0)
            """, otherClaimId, paymentId);
        var pendingBefore = jdbcTemplate.queryForMap(sealRow, otherClaimId);
        assertNoRefundDecision(noRefundRequest(path + "/manual-no-refund", token, manual), paymentId, claimId, "UNCONFIRMED", "OTHER_CANCEL_PENDING");
        assertNoRefundDecision(noRefundRequest(path + "/void", token, decision), paymentId, claimId, "UNCONFIRMED", "OTHER_CANCEL_PENDING");

        assertThat(jdbcTemplate.queryForMap(sealRow, claimId)).isEqualTo(originalSeal);
        assertThat(jdbcTemplate.queryForMap(evidenceRow, claimId)).isEqualTo(originalEvidence);
        assertThat(jdbcTemplate.queryForMap(sealRow, otherClaimId)).isEqualTo(pendingBefore);
        assertThat(jdbcTemplate.queryForList("select claim_id from payment.payment_cancel where payment_id = ?", Long.class, paymentId))
            .containsExactlyInAnyOrder(claimId, otherClaimId);
        assertThat(jdbcTemplate.queryForList("select claim_id from payment.payment_manual_no_refund_evidence where payment_id = ?",
            Long.class, paymentId)).containsExactly(claimId);
        assertThat(jdbcTemplate.queryForMap("select * from payment.payment where id = ?", paymentId)).isEqualTo(originalPayment);
        assertThat(toss.getAllServeEvents()).isEmpty();
        assertThat(order.getAllServeEvents()).isEmpty();
    }

    private MvcTestResult noRefundRequest(String path, String token, String content) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content(content).exchange();
    }

    private static void assertNoRefundDecision(MvcTestResult result, long paymentId, long claimId, String outcome, String reason) {
        assertThat(result).hasStatusOk();
        var envelope = body(result);
        var data = envelope.path("dataBody");
        assertThat(envelope.at("/dataHeader/success").asBoolean()).isTrue();
        assertThat(data.path("paymentId").stringValue()).isEqualTo(Long.toString(paymentId));
        assertThat(data.path("claimId").stringValue()).isEqualTo(Long.toString(claimId));
        assertThat(data.path("outcome").stringValue()).isEqualTo(outcome);
        assertThat(data.path("reason").stringValue()).isEqualTo(reason);
        assertThat(data.path("sealed").asBoolean()).isTrue();
        assertThat(data.at("/retainedAmount/amount").asLong()).isEqualTo(AMOUNT);
        assertThat(data.at("/retainedAmount/currency").stringValue()).isEqualTo("KRW");
        assertThat(data.has("actorId")).isFalse();
        assertThat(data.has("source")).isFalse();
        assertThat(data.has("memo")).isFalse();
    }

    @Test
    @DisplayName("USD 결제 대기 주문은 준비 API에서 409 PAYMENT_005로 거절되며 결제와 결제 이벤트를 저장하지 않는다")
    void rejectsUsdOrderBeforeCreatingPayment() {
        long orderId = pendingOrder(8_950, CurrencyCode.USD);

        MvcTestResult result = requestPrepare(orderId);

        assertThat(result).hasStatus(409);
        assertThat(codeOf(result)).isEqualTo("PAYMENT_005");
        assertThat(jdbcTemplate.queryForObject("select count(*) from payment.payment where order_id = ?", Long.class, orderId)).isZero();
        assertThat(jdbcTemplate.queryForObject("select count(*) from payment.outbox where aggregate_id = ?", Long.class, Long.toString(orderId))).isZero();
        order.verify(1, getRequestedFor(urlPathEqualTo("/internal/v1/orders/" + orderId + "/payment-summary")));
        assertThat(toss.getAllServeEvents()).isEmpty();
    }

    @ParameterizedTest(name = "응답 주문 ID 불일치={0}, 금액={1}, 통화={2}")
    @CsvSource({
        "false, 129000, USD, 409, PAYMENT_012",
        "false, 129001, KRW, 409, PAYMENT_012",
        "true, 129000, KRW, 503, PAYMENT_011"
    })
    @DisplayName("승인 직전 주문 원본의 금액·통화·주문 ID가 다르면 결제사 호출 없이 READY를 보존한다")
    void rejectsMismatchedOrderOnRecheck(boolean wrongOrderId, long orderAmount, CurrencyCode orderCurrency, int status, String code) {
        long orderId = ORDER_IDS.incrementAndGet();
        Instant dueAt = futurePaymentDue();
        stubPendingOrder(orderId, AMOUNT, CurrencyCode.KRW, dueAt);
        String pgOrderId = prepare(orderId);
        long version = versionOf(pgOrderId);
        stubPendingOrder(orderId, wrongOrderId ? orderId + 1 : orderId, orderAmount, orderCurrency, dueAt);

        MvcTestResult result = confirm(UUID.randomUUID(), pgOrderId, paymentKey(pgOrderId));

        assertThat(result).hasStatus(status);
        assertThat(codeOf(result)).isEqualTo(code);
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("READY");
        assertThat(versionOf(pgOrderId)).isEqualTo(version);
        assertThat(approvedEventsOf(pgOrderId)).isZero();
        order.verify(2, getRequestedFor(urlPathEqualTo("/internal/v1/orders/" + orderId + "/payment-summary")));
        assertThat(toss.getAllServeEvents()).isEmpty();
    }

    @ParameterizedTest(name = "잘못된 승인 금액={0} {1}, 정정 승인 간편결제={2}")
    @CsvSource({"129001, KRW, 카카오페이", "129000, USD, 네이버페이"})
    @DisplayName("승인 본문 금액·통화가 다르면 원격 호출 없이 거절하고 같은 키로 정정한 KRW 간편결제를 승인한다")
    void rejectsMismatchedConfirmAmountAndAllowsKrwCorrection(long inputAmount, CurrencyCode inputCurrency, String provider) {
        long orderId = pendingOrder();
        String pgOrderId = prepare(orderId);
        String paymentKey = paymentKey(pgOrderId);
        UUID key = UUID.randomUUID();
        long version = versionOf(pgOrderId);
        var orderSummary = urlPathEqualTo("/internal/v1/orders/" + orderId + "/payment-summary");

        MvcTestResult rejected = confirm(key, pgOrderId, paymentKey, inputAmount, inputCurrency);

        assertThat(rejected).hasStatus(400);
        assertThat(codeOf(rejected)).isEqualTo("PAYMENT_008");
        order.verify(1, getRequestedFor(orderSummary));
        assertThat(order.getAllServeEvents()).hasSize(1);
        assertThat(toss.getAllServeEvents()).isEmpty();
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("READY");
        assertThat(versionOf(pgOrderId)).isEqualTo(version);
        assertThat(jdbcTemplate.queryForMap("select payment_key, approval_idempotency_key from payment.payment where pg_order_id = ?", pgOrderId))
            .containsEntry("payment_key", null).containsEntry("approval_idempotency_key", null);
        assertThat(approvedEventsOf(pgOrderId)).isZero();

        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossJson(200, """
            {"paymentKey":"%s","orderId":"%s","currency":"KRW","method":"간편결제","totalAmount":%d,"balanceAmount":%d,
             "status":"DONE","approvedAt":"2026-10-21T10:00:03+09:00","easyPay":{"provider":"%s"}}
            """.formatted(paymentKey, pgOrderId, AMOUNT, AMOUNT, provider))));

        MvcTestResult approved = confirm(key, pgOrderId, paymentKey);

        assertThat(approved).hasStatusOk();
        assertThat(approved).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("DONE");
        assertThat(approved).bodyJson().extractingPath("$.dataBody.method.code").isEqualTo("EASY_PAY");
        assertThat(approved).bodyJson().extractingPath("$.dataBody.easyPayProvider").isEqualTo(provider);
        assertThat(approved).bodyJson().extractingPath("$.dataBody.amount.currency").isEqualTo("KRW");
        order.verify(2, getRequestedFor(orderSummary));
        assertThat(order.getAllServeEvents()).hasSize(2);
        assertThat(toss.getAllServeEvents()).hasSize(1);
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)).withRequestBody(equalToJson("""
            {"paymentKey":"%s","orderId":"%s","amount":%d}
            """.formatted(paymentKey, pgOrderId, AMOUNT))));
        assertThat(jdbcTemplate.queryForMap("""
            select status, gateway, method, easy_pay_provider, total_currency, approval_idempotency_key
              from payment.payment where pg_order_id = ?
            """, pgOrderId)).containsEntry("status", "DONE").containsEntry("gateway", "TOSS").containsEntry("method", "EASY_PAY")
            .containsEntry("easy_pay_provider", provider).containsEntry("total_currency", "KRW").containsEntry("approval_idempotency_key", key.toString());
        assertThat(approvedEventsOf(pgOrderId)).isEqualTo(1);
        String event = jdbcTemplate.queryForObject("""
            select payload from payment.outbox where aggregate_id = ? and event_type = 'payment-approved'
            """, String.class, Long.toString(orderId));
        JsonNode payload = JSON.readTree(event).path("payload");
        assertThat(payload.path("currency").asString()).isEqualTo("KRW");
        assertThat(payload.path("amount").asLong()).isEqualTo(AMOUNT);
        assertThat(payload.path("method").asString()).isEqualTo("EASY_PAY");
    }

    @Test
    @DisplayName("준비 → 승인 — 토스 200 DONE 이면 DONE 200, 토스에는 결제 시도 아이디를 멱등 키로 한 번 보낸다")
    void approves() {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(pgOrderId)));

        MvcTestResult result = confirm(UUID.randomUUID(), pgOrderId, paymentKey(pgOrderId));

        assertThat(result).hasStatusOk();
        assertThat(statusOf(result)).isEqualTo("DONE");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("DONE");
        // DONE 기록과 같은 커밋으로 결제 승인 이벤트 한 건이 outbox 에 남는다 (#308, 메시징이 꺼져 있어도 저장된다)
        assertThat(approvedEventsOf(pgOrderId)).isEqualTo(1);
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)).withHeader("Idempotency-Key",
            com.github.tomakehurst.wiremock.client.WireMock.equalTo(pgOrderId)));
    }

    @Test
    @DisplayName("토스 거절 → FAILED 200 과 실패 사유")
    void rejects() {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossJson(403, "{\"code\":\"REJECT_CARD_COMPANY\",\"message\":\"카드사 거절\"}")));

        MvcTestResult result = confirm(UUID.randomUUID(), pgOrderId, paymentKey(pgOrderId));

        assertThat(result).hasStatusOk();
        assertThat(statusOf(result)).isEqualTo("FAILED");
        assertThat(body(result).path("dataBody").path("failure").path("code").asString()).isEqualTo("REJECT_CARD_COMPANY");
        assertThat(approvedEventsOf(pgOrderId)).isZero();
        assertThat(body(result).path("dataBody").path("failure").path("message").asString())
            .isEqualTo("결제를 완료하지 못했습니다. 다른 결제 수단으로 다시 시도해 주세요.");
        MvcTestResult queried = mvc.get().uri("/api/v1/payments/" + pgOrderId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
        assertThat(queried).hasStatusOk();
        assertThat(body(queried).path("dataBody").path("failure").path("message").asString())
            .isEqualTo("결제를 완료하지 못했습니다. 다른 결제 수단으로 다시 시도해 주세요.");
        assertThat(jdbcTemplate.queryForObject("select failure_message from payment.payment where pg_order_id = ?", String.class, pgOrderId))
            .isEqualTo("카드사 거절");
    }

    @Test
    @DisplayName("USD 승인 응답으로 보류되면 고객 재요청은 재승인 없이 UNKNOWN을 반환하고 PG 조회로 만료를 확인한다")
    void holdsApprovalWithDifferentCurrencyUntilInquiryConfirmsFailure() {
        long orderId = pendingOrder();
        String pgOrderId = prepare(orderId);
        String paymentKey = paymentKey(pgOrderId);
        UUID key = UUID.randomUUID();
        String inquiryPath = "/v1/payments/" + paymentKey;
        // 1290.00 USD도 최소단위 숫자는 129000이다. 통화만 달라도 승인하면 안 된다.
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossJson(200, """
            {"paymentKey":"%s","orderId":"%s","currency":"USD","method":"카드","totalAmount":1290.00,
             "status":"DONE","approvedAt":"2026-10-21T10:00:03+09:00"}
            """.formatted(paymentKey, pgOrderId))));
        toss.stubFor(get(urlEqualTo(inquiryPath)).willReturn(tossJson(200, """
            {"paymentKey":"%s","orderId":"%s","status":"EXPIRED"}
            """.formatted(paymentKey, pgOrderId))));

        MvcTestResult confirmed = confirm(key, pgOrderId, paymentKey);

        assertThat(confirmed).hasStatusOk();
        assertThat(statusOf(confirmed)).isEqualTo("UNKNOWN");
        var stored = jdbcTemplate.queryForMap("""
            select id, status, unknown_reason, total_amount, total_currency from payment.payment where pg_order_id = ?
            """, pgOrderId);
        assertThat(stored).containsEntry("status", "UNKNOWN").containsEntry("unknown_reason", "APPROVAL_MISMATCH")
            .containsEntry("total_amount", AMOUNT).containsEntry("total_currency", "KRW");
        assertThat(approvedEventsOf(pgOrderId)).isZero();

        long unknownVersion = versionOf(pgOrderId);
        for (UUID replayKey : List.of(key, UUID.randomUUID())) {
            MvcTestResult replayed = confirm(replayKey, pgOrderId, paymentKey);

            assertThat(replayed).hasStatusOk();
            assertThat(statusOf(replayed)).isEqualTo("UNKNOWN");
        }
        assertThat(versionOf(pgOrderId)).isEqualTo(unknownVersion);
        assertThat(approvedEventsOf(pgOrderId)).isZero();
        order.verify(2, getRequestedFor(urlPathEqualTo("/internal/v1/orders/" + orderId + "/payment-summary")));
        assertThat(order.getAllServeEvents()).hasSize(2);
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
        assertThat(toss.getAllServeEvents()).hasSize(1);

        // 공유 픽스처의 다른 행과 무관하게 이 결제 건만 복구한다.
        Instant tickNow = Instant.now().plus(recoveryProperties.unknownInquiryAfter());
        var snapshot = recoveryProcessor.prepare((Long) stored.get("id"), PaymentStatus.UNKNOWN, tickNow).orElseThrow();
        var inquiry = gateway.inquireByPaymentKey(snapshot.paymentKey(), snapshot.pgOrderId());
        recoveryProcessor.finish(snapshot, inquiry, tickNow);

        MvcTestResult queried = mvc.get().uri("/api/v1/payments/" + pgOrderId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();

        assertThat(queried).hasStatusOk();
        assertThat(statusOf(queried)).isEqualTo("FAILED");
        assertThat(body(queried).path("dataBody").path("failure").path("code").asString()).isEqualTo("EXPIRED");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("FAILED");

        long failedVersion = versionOf(pgOrderId);
        MvcTestResult replayedAfterFailure = confirm(key, pgOrderId, paymentKey);
        assertThat(replayedAfterFailure).hasStatusOk();
        assertThat(statusOf(replayedAfterFailure)).isEqualTo("FAILED");
        MvcTestResult newKeyAfterFailure = confirm(UUID.randomUUID(), pgOrderId, paymentKey);
        assertThat(newKeyAfterFailure).hasStatus(409);
        assertThat(codeOf(newKeyAfterFailure)).isEqualTo("PAYMENT_006");

        assertThat(versionOf(pgOrderId)).isEqualTo(failedVersion);
        assertThat(approvedEventsOf(pgOrderId)).isZero();
        assertThat(order.getAllServeEvents()).hasSize(2);
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
        toss.verify(1, getRequestedFor(urlEqualTo(inquiryPath)));
        assertThat(toss.getAllServeEvents()).hasSize(2);
    }

    @Test
    @DisplayName("합성 USD 1센트 부분취소의 응답이 미확정이면 같은 클레임으로 다시 시도하고 확정 뒤에는 재호출하지 않는다")
    void retriesUnconfirmedUsdPartialCancellation() {
        long paymentId = ORDER_IDS.incrementAndGet();
        long orderId = ORDER_IDS.incrementAndGet();
        long claimId = ORDER_IDS.incrementAndGet();
        String pgOrderId = "synthetic-usd-cancel-" + orderId;
        String paymentKey = paymentKey(pgOrderId);
        jdbcTemplate.update("""
            insert into payment.payment (id, created_at, updated_at, active_order_id, approved_at, gateway, member_id, method,
                order_id, order_name, order_synced, payment_key, pg_order_id, status, total_amount, total_currency, version)
            values (?, now(), now(), ?, now(), 'TOSS', ?, 'CARD', ?, '합성 주문', true, ?, ?, 'DONE', 8950, 'USD', 0)
            """, paymentId, orderId, TestTokens.MEMBER_ID, orderId, paymentKey, pgOrderId);
        var cancelPath = urlEqualTo("/v1/payments/" + paymentKey + "/cancel");
        String response = """
            {"paymentKey":"%s","orderId":"%s","currency":"USD","status":"PARTIAL_CANCELED","totalAmount":89.50,"balanceAmount":%s}
            """;
        String ledger = "select claim_id, amount, currency, status, version from payment.payment_cancel where payment_id = ?";
        String serviceToken = TestServiceTokens.bearer("order-service", "payment-service");
        toss.stubFor(post(cancelPath).willReturn(tossJson(200, response.formatted(paymentKey, pgOrderId, "89.4901"))));

        MvcTestResult unconfirmed = cancel(paymentId, claimId, serviceToken);

        assertThat(unconfirmed).hasStatus(503);
        assertThat(codeOf(unconfirmed)).isEqualTo("PAYMENT_018");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("DONE");
        assertThat(jdbcTemplate.queryForMap(ledger, paymentId)).containsEntry("claim_id", claimId)
            .containsEntry("amount", 1L).containsEntry("currency", "USD").containsEntry("status", "PENDING");
        toss.verify(1, postRequestedFor(cancelPath));
        toss.resetMappings();
        toss.stubFor(post(cancelPath).willReturn(tossJson(200, response.formatted(paymentKey, pgOrderId, "89.49"))));

        MvcTestResult confirmed = cancel(paymentId, claimId, serviceToken);

        assertThat(confirmed).hasStatusOk();
        assertThat(body(confirmed).at("/dataBody/canceledAmount").asLong()).isEqualTo(1);
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("PARTIAL_CANCELED");
        var confirmedLedger = jdbcTemplate.queryForMap(ledger, paymentId);
        assertThat(confirmedLedger).containsEntry("claim_id", claimId).containsEntry("amount", 1L)
            .containsEntry("currency", "USD").containsEntry("status", "SUCCEEDED");
        long confirmedVersion = versionOf(pgOrderId);

        assertThat(cancel(paymentId, claimId, serviceToken)).hasStatusOk();
        assertThat(jdbcTemplate.queryForMap(ledger, paymentId)).isEqualTo(confirmedLedger);
        assertThat(versionOf(pgOrderId)).isEqualTo(confirmedVersion);
        toss.verify(2, postRequestedFor(cancelPath).withRequestBody(equalToJson("{\"cancelAmount\":0.01}", false, true)));
        assertThat(toss.getAllServeEvents()).hasSize(2);
    }

    private MvcTestResult cancel(long paymentId, long claimId, String serviceToken) {
        return mvc.post().uri("/internal/v1/payments/{paymentId}/cancellations", paymentId)
            .header(HttpHeaders.AUTHORIZATION, serviceToken).header("Idempotency-Key", Long.toString(claimId))
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"claimId":"%d","amount":1,"currency":"USD"}
                """.formatted(claimId)).exchange();
    }

    @Test
    @DisplayName("토스 응답 타임아웃 → UNKNOWN 200 (실패가 아니다)")
    void timeoutIsUnknown() {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(pgOrderId).withFixedDelay(TOSS_READ_TIMEOUT_MILLIS * 2)));

        MvcTestResult result = confirm(UUID.randomUUID(), pgOrderId, paymentKey(pgOrderId));

        assertThat(result).hasStatusOk();
        assertThat(statusOf(result)).isEqualTo("UNKNOWN");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("UNKNOWN");
        assertThat(approvedEventsOf(pgOrderId)).isZero();
    }

    @Test
    @DisplayName("보내지 못함(키 설정 오류 401) → READY 로 되돌리고 503 PAYMENT_010 + Retry-After. 같은 본문 재시도는 DONE")
    void notSentThenRetry() {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).inScenario("retry").whenScenarioStateIs(Scenario.STARTED)
            .willReturn(tossJson(401, "{\"code\":\"UNAUTHORIZED_KEY\",\"message\":\"키 오류\"}")).willSetStateTo("fixed"));
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).inScenario("retry").whenScenarioStateIs("fixed").willReturn(tossDone(pgOrderId)));
        UUID key = UUID.randomUUID();

        MvcTestResult first = confirm(key, pgOrderId, paymentKey(pgOrderId));

        assertThat(first).hasStatus(503);
        assertThat(codeOf(first)).isEqualTo("PAYMENT_010");
        assertThat(first).headers().hasValue(HttpHeaders.RETRY_AFTER, "5");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("READY");

        MvcTestResult retried = confirm(key, pgOrderId, paymentKey(pgOrderId));

        assertThat(retried).hasStatusOk();
        assertThat(statusOf(retried)).isEqualTo("DONE");
        toss.verify(2, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
    }

    @Test
    @DisplayName("동시 승인 2건 — 토스 승인 요청은 한 번이다. 하나는 DONE 200, 다른 하나는 처리 중 409 PAYMENT_007 (또는 끝난 뒤면 DONE)")
    void concurrentConfirmsCallTossOnce() throws Exception {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(pgOrderId).withFixedDelay(500)));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcTestResult>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                UUID key = UUID.randomUUID();
                Callable<MvcTestResult> call = () -> {
                    start.await();
                    return confirm(key, pgOrderId, paymentKey(pgOrderId));
                };
                futures.add(executor.submit(call));
            }
            start.countDown();
            List<MvcTestResult> results = new ArrayList<>();
            for (Future<MvcTestResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            assertThat(results).filteredOn(result -> result.getResponse().getStatus() == 200)
                .allSatisfy(result -> assertThat(statusOf(result)).isEqualTo("DONE")).isNotEmpty();
            assertThat(results).filteredOn(result -> result.getResponse().getStatus() != 200)
                .allSatisfy(result -> assertThat(codeOf(result)).isEqualTo("PAYMENT_007"));
        } finally {
            executor.shutdownNow();
        }
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("DONE");
        assertThat(approvedEventsOf(pgOrderId)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 키의 재전송은 처음 결과 200 그대로 — 저장하지 않아 버전이 그대로이고 토스를 다시 부르지 않는다")
    void sameKeyReplayDoesNotWrite() {
        String pgOrderId = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(pgOrderId)));
        UUID key = UUID.randomUUID();
        assertThat(statusOf(confirm(key, pgOrderId, paymentKey(pgOrderId)))).isEqualTo("DONE");
        long version = versionOf(pgOrderId);

        MvcTestResult replay = confirm(key, pgOrderId, paymentKey(pgOrderId));

        assertThat(replay).hasStatusOk();
        assertThat(statusOf(replay)).isEqualTo("DONE");
        assertThat(versionOf(pgOrderId)).isEqualTo(version);
        assertThat(approvedEventsOf(pgOrderId)).isEqualTo(1);
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
    }

    @Test
    @DisplayName("같은 키로 다른 결제를 승인하려 하면 409 PAYMENT_014 — 토스를 부르지 않는다")
    void sameKeyOtherPaymentConflicts() {
        String first = prepare(pendingOrder());
        String second = prepare(pendingOrder());
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(first)));
        UUID key = UUID.randomUUID();
        assertThat(statusOf(confirm(key, first, paymentKey(first)))).isEqualTo("DONE");

        MvcTestResult reused = confirm(key, second, paymentKey(second));

        assertThat(reused).hasStatus(409);
        assertThat(codeOf(reused)).isEqualTo("PAYMENT_014");
        assertThat(dbStatusOf(second)).isEqualTo("READY");
        toss.verify(1, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
    }

    @Test
    @DisplayName("승인 직전 주문을 다시 확인한다 — 준비 뒤 주문이 취소됐으면 409 PAYMENT_003 이고 토스를 부르지 않으며 결제 시도는 READY 그대로다")
    void confirmRechecksOrder() {
        long orderId = pendingOrder();
        String pgOrderId = prepare(orderId);
        String canceled = """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"orderId":"%d","memberId":"%d","status":"CANCELED","totalAmount":{"amount":%d,"currency":"KRW"},
               "orderName":"테스트 저고리 외 1건","paymentDueAt":"%s"}}
            """.formatted(orderId, TestTokens.MEMBER_ID, AMOUNT, Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS));
        order.stubFor(get(urlPathEqualTo("/internal/v1/orders/" + orderId + "/payment-summary"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(canceled)));
        toss.stubFor(post(urlEqualTo(CONFIRM_PATH)).willReturn(tossDone(pgOrderId)));

        MvcTestResult result = confirm(UUID.randomUUID(), pgOrderId, paymentKey(pgOrderId));

        assertThat(result).hasStatus(409);
        assertThat(codeOf(result)).isEqualTo("PAYMENT_003");
        assertThat(dbStatusOf(pgOrderId)).isEqualTo("READY");
        toss.verify(0, postRequestedFor(urlEqualTo(CONFIRM_PATH)));
    }

    @Test
    @DisplayName("같은 주문의 결제 준비를 다시 부르면 같은 결제 시도를 200 으로 돌려준다")
    void prepareIsIdempotentPerOrder() {
        long orderId = pendingOrder();
        String pgOrderId = prepare(orderId);

        MvcTestResult again = mvc.post().uri("/api/v1/payments").header(HttpHeaders.AUTHORIZATION, bearer())
            .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"" + orderId + "\"}").exchange();

        assertThat(again).hasStatusOk();
        assertThat(body(again).path("dataBody").path("pgOrderId").asString()).isEqualTo(pgOrderId);
    }
}
