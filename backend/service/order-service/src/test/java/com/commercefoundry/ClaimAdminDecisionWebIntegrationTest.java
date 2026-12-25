package com.commercefoundry;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.order.application.exception.StockReservationException;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.StockRestorationPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.global.properties.ClaimManualNoRefundProperties;
import com.commercefoundry.global.properties.ClaimUnreconciledRefundProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 어드민 수동 환불 확정 · 복원 생략 종결 (#17 A3) · 반품 승인 · 거절 (#17 B2c-2) · 결제 후 취소 거절 (#17 A4) · '환불 없음' 수동 확정 (#795) — 실제 JWT · 권한 ·
 * Facade · 단계별 트랜잭션 · H2 를 관통하고 payment(환불 · 무환불 판정 · 수동 봉인) · product 호출만 스텁한다.
 * 스텁은 실제 PG 환불의 증거가 아니다. 테스트 값은 모두 가짜다.
 *
 * <p>애노테이션 · 빈 대체(필드 이름까지)는 {@code ClaimAdminRetryWebIntegrationTest} · {@code OrderCancellationWebIntegrationTest} 와 같아 Spring 컨텍스트 캐시를
 * 공유한다 — 컨텍스트가 늘면 CI 에서 메모리가 모자란다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
// 수동 환불 확정은 이어지는 복원을 스케줄러가 따라갈 수 있어야 열린다. 스케줄러가 시험 중에 돌지 않게 주기를 길게 둔다
// 주문 정리(#695 PR-3)는 기능 플래그가 켜져야 실행된다 — 다른 두 웹 통합 시험도 컨텍스트를 같이 쓰도록 같은 값을 둔다
@TestPropertySource(properties = {"order.cancellation.retry.enabled=true", "order.cancellation.retry.interval=1h", "order.claim.order-settlement.enabled=true"})
class ClaimAdminDecisionWebIntegrationTest {

    private static final String REASON = "결제 관리 화면에서 취소 완료 확인";

    @Autowired MockMvcTester mvc;
    @Autowired OrderRepositoryPort orders;
    @Autowired OrderPaymentRepositoryPort payments;
    @Autowired SnowflakeIdGenerator ids;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean PaymentCancelPort paymentCancelPort;
    @MockitoBean StockRestorationPort stockRestorationPort;
    /** 쓰지 않지만 다른 취소 웹 통합 시험과 빈 구성을 같게 둬 컨텍스트를 공유한다. */
    @MockitoSpyBean OrderCancellationPipelineProcessor pipeline;
    /** 쓰지 않지만 다른 취소 웹 통합 시험과 빈 구성을 같게 둬 컨텍스트를 공유한다. */
    @MockitoSpyBean ClaimRepositoryPort claimRepository;
    /**
     * '환불 없음' 수동 확정 플래그(#795) — 실제 값은 기본 false 이고, 켜진 경우를 보는 시험만 {@code doReturn(true)} 로 켠다(spy 는 시험마다 되돌아간다).
     * 다른 두 웹 통합 시험도 같은 이름의 spy 를 둬 컨텍스트를 공유한다.
     */
    @MockitoSpyBean ClaimManualNoRefundProperties manualNoRefundProperties;
    /** 대조 불가 결제의 환불 근거 플래그(#879) — 위와 같은 이유로 세 웹 통합 시험이 같은 spy 를 둔다. 실제 값은 기본 false 다. */
    @MockitoSpyBean ClaimUnreconciledRefundProperties unreconciledRefundProperties;

    /** 외부 확인 환불 기록을 부를 때마다 본 "실제 트랜잭션 진행 중" 여부 (#693) — Answer 안 단언이 MVC 처리에 묻혀도 시험 본문에서 다시 본다. */
    private final List<Boolean> transactionActiveOnExternalRefund = new java.util.ArrayList<>();

    @BeforeEach
    void succeedByDefault() {
        when(paymentCancelPort.cancel(anyLong(), anyLong(), any())).thenReturn(PaymentCancelQueryResult.succeeded());
        // 수동 환불 확정은 payment 외부 확인 환불 기록이 확정을 허락해야 이어진다(#693) — 기본은 결제사 관리자 화면 환불이 원장에 기록된 답이다
        externalRefundAnswers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.PG, true, "PG_VERIFIED"));
    }

    /**
     * 외부 확인 환불 기록 스텁 (#693) — 실제 Spring 프록시(Facade · Processor 의 {@code Propagation.NEVER}) 경로에서 부를 때 트랜잭션 밖인지 Answer 안에서 단언한다.
     * PG 잔액 조회를 기다리는 원격이라 DB 커넥션 · 주문 잠금을 쥔 채 부르면 안 된다.
     * {@code doAnswer().when()} 으로 건다 — {@code when(mock.call())} 로 다시 걸면 스텁하는 순간 앞 Answer 가 한 번 불려 기록이 하나 더 쌓인다.
     */
    private void externalRefundAnswers(PaymentExternalRefundQueryResult result) {
        doAnswer(invocation -> {
            boolean active = TransactionSynchronizationManager.isActualTransactionActive();
            transactionActiveOnExternalRefund.add(active);
            assertThat(active).as("payment 외부 확인 환불 기록은 트랜잭션 밖에서만 부른다").isFalse();
            return result;
        }).when(paymentCancelPort).recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any());
    }

    Order paidOrder() {
        Order order = Order.place(ids.generateId(), TestTokens.MEMBER_ID, domesticQuote(quoteLine(101, 10_000, 2)), ids::generateId, address("KR"),
            ids.generateId(), Instant.now().plusSeconds(600));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            orders.insert(order, OrderStatusHistory.created(ids.generateId(), order));
            jdbc.update("update orders.orders set status = 'PAID', version = version + 1 where id = ?", order.id());
            Order paid = new Order(order.id(), order.memberId(), OrderStatus.PAID, order.quote(), order.itemIds(), order.shippingAddress(),
                order.stockReservationId(), order.paymentDueAt(), null, null, null, 1L);
            payments.insert(OrderPayment.paid(ids.generateId(), paid, ids.generateId(), order.quote().totalAmount(), Instant.now(), UUID.randomUUID()));
        });
        return order;
    }

    private static String bearer(long member, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(member, role).tokenValue();
    }

    private void customerCancel(long orderId) {
        assertThat(mvc.post().uri("/api/v1/orders/{orderId}/cancellation", orderId).header(HttpHeaders.AUTHORIZATION, bearer(TestTokens.MEMBER_ID,
            MemberRole.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"ORDER_MISTAKE\"}").exchange()).hasStatus(200);
    }

    Map<String, Object> claim(long orderId) {
        return jdbc.queryForMap("select id, status, failure_code, decision_reason, decided_by_member_id, decision_failure_code, version from orders.claim "
            + "where order_id = ? and type = 'CANCELLATION'", orderId);
    }

    private long claimId(long orderId) {
        return ((Number) claim(orderId).get("id")).longValue();
    }

    long version(long orderId) {
        return ((Number) claim(orderId).get("version")).longValue();
    }

    String orderStatus(long orderId) {
        return jdbc.queryForObject("select status from orders.orders where id = ?", String.class, orderId);
    }

    private MvcTestResult detail(long claimId) {
        return mvc.get().uri("/api/v1/admin/claims/{claimId}", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, MemberRole.ADMIN)).exchange();
    }

    private MvcTestResult decide(String action, long claimId, long expectedVersion, MemberRole role) {
        if (action.equals("refund-confirmation")) {
            return confirmRefund(claimId, expectedVersion, role, ManualRefundChannel.PG);
        }
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/" + action, claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + expectedVersion + ",\"reason\":\"" + REASON + "\"}").exchange();
    }

    /** 수동 환불 확정만 실제로 환불한 경로(channel)를 받는다 (#693). */
    private MvcTestResult confirmRefund(long claimId, long expectedVersion, MemberRole role, ManualRefundChannel channel) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/refund-confirmation", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedVersion\":" + expectedVersion + ",\"reason\":\"" + REASON + "\",\"channel\":\"" + channel.name() + "\"}").exchange();
    }

    void neverRecordsExternalRefund() {
        verify(paymentCancelPort, never()).recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any());
    }

    /** 결제사가 거절해 환불 실패로 멈춘 취소 — 주문은 취소 요청 그대로다. */
    private long rejectedRefundClaim(Order order) {
        when(paymentCancelPort.cancel(anyLong(), anyLong(), any())).thenReturn(PaymentCancelQueryResult.rejected("PAYMENT_019"));
        customerCancel(order.id());
        assertThat(claim(order.id())).containsEntry("status", "REFUND_FAILED").containsEntry("failure_code", "PAYMENT_019");
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        return claimId(order.id());
    }

    @Test
    @DisplayName("거절된 환불을 대표가 확정하면 결제사 환불을 다시 요청하지 않고 payment 에 먼저 기록한 뒤 주문 취소 완료(ADMIN 이력 · 사유) → 재고 복원까지 이어 상세에 결정이 보인다")
    void confirmedRefundCompletesCancellation() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);

        MvcTestResult before = detail(claimId);
        assertThat(before).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("REFUND_REJECTED");
        assertThat(before).bodyJson().extractingPath("$.dataBody.recovery.retryable").isEqualTo(false);
        assertThat(before).bodyJson().extractingPath("$.dataBody.recovery.refundConfirmable").isEqualTo(true);
        assertThat(before).bodyJson().extractingPath("$.dataBody.recovery.completable").isEqualTo(false);
        assertThat(before).bodyJson().extractingPath("$.dataBody.recovery.lastDecision").isNull();
        assertThat(before).bodyJson().extractingPath("$.dataBody.refundConfirmation").isNull();
        long seen = version(order.id());

        MvcTestResult confirmed = decide("refund-confirmation", claimId, seen, MemberRole.OWNER);

        assertThat(confirmed).hasStatus(200);
        // 결제 기록 결과는 이 응답에만 있다 — 경로는 payment 원장의 값이다(#693)
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.outcome.code").isEqualTo("RECORDED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.channel.code").isEqualTo("PG");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.pgReconciled").isEqualTo(true);
        verify(paymentCancelPort, times(1)).recordExternalRefund(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount(),
            ManualRefundChannel.PG, null);
        // 실제 프록시 경로에서도 payment 기록은 트랜잭션 밖이다(tx1 이 끝난 뒤 · tx2 전)
        assertThat(transactionActiveOnExternalRefund).containsExactly(false);
        assertThat(detail(claimId)).bodyJson().extractingPath("$.dataBody.refundConfirmation").isNull();
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("NO_ACTION");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.refundConfirmable").isEqualTo(false);
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(REASON);
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.decidedAt").isNotNull();
        assertThat(confirmed.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
            .doesNotContain("decidedBy").doesNotContain("PAYMENT_019");
        assertThat(orderStatus(order.id())).isEqualTo("CANCELED");
        assertThat(jdbc.queryForMap("select from_status, changed_by_type, changed_by_id, reason from orders.order_status_history "
            + "where order_id = ? and to_status = 'CANCELED'", order.id()))
            .containsEntry("from_status", "CANCEL_REQUESTED").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", REASON)
            .hasEntrySatisfying("changed_by_id", id -> assertThat(((Number) id).longValue()).isEqualTo(1L));
        assertThat(claim(order.id())).containsEntry("decision_reason", REASON).containsEntry("decision_failure_code", "PAYMENT_019")
            .containsEntry("failure_code", null);
        verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
        verify(stockRestorationPort, times(1)).restoreCancellation(eq(claimId), anyLong(), any());

        // 같은 화면으로 다시 보낸 확정(더블클릭 · 재전송)은 버전이 올라 409 ORDER_037 이고 아무것도 다시 하지 않는다 — payment 도 다시 부르지 않는다(tx1 에서 막힌다)
        MvcTestResult replay = decide("refund-confirmation", claimId, seen, MemberRole.OWNER);
        assertThat(replay).hasStatus(409);
        assertThat(replay).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
        assertThat(detail(claimId)).bodyJson().extractingPath("$.dataBody.decisionHistory.length()").isEqualTo(1);
        verify(stockRestorationPort, times(1)).restoreCancellation(anyLong(), anyLong(), any());
        verify(paymentCancelPort, times(1)).recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any());
    }

    @ParameterizedTest(name = "{0} → {1} {2}")
    @CsvSource({"UNCONFIRMED, 409, ORDER_062", "UNAVAILABLE, 503, ORDER_063"})
    @DisplayName("수동 환불 확정 — payment 가 확정을 허락하지 않으면(확인 못 함 062 · 확인 불가 063) 클레임 · 주문 · 이력이 그대로이고 재고 복원을 부르지 않는다 (#693)")
    void unrecordedPaymentChangesNothing(PaymentExternalRefundQueryResult.Outcome outcome, int status, String code) {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        externalRefundAnswers(outcome == PaymentExternalRefundQueryResult.Outcome.UNCONFIRMED
            ? PaymentExternalRefundQueryResult.unconfirmed(PaymentExternalRefundQueryResult.UnconfirmedReason.WAITING, "REJECTION_SETTLING")
            : PaymentExternalRefundQueryResult.unavailable("PG_UNAVAILABLE"));
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());

        MvcTestResult result = confirmRefund(claimId, version(order.id()), MemberRole.OWNER, ManualRefundChannel.OFF_PG);

        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
            .doesNotContain("REJECTION_SETTLING").doesNotContain("PG_UNAVAILABLE").doesNotContain("WAITING");
        assertThat(claim(order.id())).isEqualTo(claimBefore);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(order.id())).isEqualTo(orderVersionBefore);
        assertThat(historyCount(order.id())).isEqualTo(historyBefore);
        verify(paymentCancelPort, times(1)).recordExternalRefund(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount(),
            ManualRefundChannel.OFF_PG, null);
        assertThat(transactionActiveOnExternalRefund).containsExactly(false);
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("수동 환불 확정 — payment 가 결제사 환불이 이미 있었다고(ALREADY_REFUNDED) 답하면 경로 없이 확정하고 응답 outcome 으로 드러낸다 (#693)")
    void alreadyRefundedPaymentConfirmsWithoutChannel() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        externalRefundAnswers(PaymentExternalRefundQueryResult.alreadyRefunded("CLAIM_REFUND_SUCCEEDED"));

        MvcTestResult confirmed = confirmRefund(claimId, version(order.id()), MemberRole.OWNER, ManualRefundChannel.OFF_PG);

        assertThat(confirmed).hasStatus(200);
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.outcome.code").isEqualTo("ALREADY_REFUNDED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.channel").isNull();
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.pgReconciled").isNull();
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
        assertThat(orderStatus(order.id())).isEqualTo("CANCELED");
    }

    private static final String TRANSFER_REFERENCE = "SYNTH-TRANSFER-01";

    private MvcTestResult confirmRefundWithEvidence(long claimId, long expectedVersion, String reason) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/refund-confirmation", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, MemberRole.OWNER))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + expectedVersion + ",\"reason\":\"" + reason
                + "\",\"channel\":\"OFF_PG\",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"" + TRANSFER_REFERENCE + "\"}").exchange();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("대조 불가 결제 — 플래그가 켜져 있으면 062 가 근거 입력을 안내하고, 근거를 함께 보내면 JWT 관리자 · 사유와 함께 payment 에 싣고 대조 없는 기록(pgReconciled=false)으로 "
        + "취소를 끝낸다. 사유 · 이체 확인번호는 로그 · 감사에 없다 (#879)")
    void unreconciledRefundIsConfirmedWithEvidence(CapturedOutput output) {
        doReturn(true).when(unreconciledRefundProperties).enabled();
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        String reason = "합성 사유 원문 879";
        externalRefundAnswers(PaymentExternalRefundQueryResult.unconfirmed(PaymentExternalRefundQueryResult.UnconfirmedReason.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED"));

        MvcTestResult refused = confirmRefund(claimId, version(order.id()), MemberRole.OWNER, ManualRefundChannel.OFF_PG);

        assertThat(refused).hasStatus(409);
        assertThat(refused).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_062");
        assertThat(refused).bodyJson().extractingPath("$.dataHeader.resultMessage").asString().contains("결제사 밖 환불", "환불일", "이체 확인번호")
            .doesNotContain("PG_CHECK_UNSUPPORTED");

        externalRefundAnswers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, false, "UNRECONCILED_EVIDENCE"));
        MvcTestResult confirmed = confirmRefundWithEvidence(claimId, version(order.id()), reason);

        assertThat(confirmed).hasStatus(200);
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.outcome.code").isEqualTo("RECORDED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.channel.code").isEqualTo("OFF_PG");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.refundConfirmation.pgReconciled").isEqualTo(false);
        verify(paymentCancelPort, times(1)).recordExternalRefund(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount(),
            ManualRefundChannel.OFF_PG, new UnreconciledRefundEvidence(1L, reason, LocalDate.of(2026, 1, 15), TRANSFER_REFERENCE));
        assertThat(orderStatus(order.id())).isEqualTo("CANCELED");
        assertThat(claim(order.id())).containsEntry("status", "COMPLETED").containsEntry("decision_reason", reason);
        assertThat(detail(claimId)).bodyJson().extractingPath("$.dataBody.refundConfirmation").isNull();
        assertThat(output.getAll()).contains("evidence=absent", "pgReconciled=false").doesNotContain(reason, TRANSFER_REFERENCE);
    }

    @Test
    @DisplayName("대조 불가 결제 — 플래그가 꺼져 있으면(기본) 근거를 보내도 payment 에 싣지 않고 지금과 같은 409 ORDER_062 다. 클레임 · 주문은 그대로다 (#879)")
    void evidenceIsWithheldWhenDisabled() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        Map<String, Object> claimBefore = claim(order.id());
        externalRefundAnswers(PaymentExternalRefundQueryResult.unconfirmed(PaymentExternalRefundQueryResult.UnconfirmedReason.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED"));

        MvcTestResult result = confirmRefundWithEvidence(claimId, version(order.id()), REASON);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_062");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").asString().contains("시스템 관리자에게 문의").doesNotContain("이체 확인번호");
        verify(paymentCancelPort, times(1)).recordExternalRefund(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount(),
            ManualRefundChannel.OFF_PG, null);
        assertThat(claim(order.id())).isEqualTo(claimBefore);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
    }

    @Test
    @DisplayName("확정 뒤 재고 복원이 거절되면 RESTORATION_FAILED 로 멈추고, 재고를 맞춘 대표가 복원 없이 종결하면 COMPLETED 다 — 복원은 다시 부르지 않는다")
    void rejectedRestorationCanBeCompletedWithoutRestoring() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        doThrow(new StockReservationException(StockReservationException.Failure.QUANTITY_EXCEEDED))
            .when(stockRestorationPort).restoreCancellation(anyLong(), anyLong(), any());

        MvcTestResult confirmed = decide("refund-confirmation", claimId, version(order.id()), MemberRole.ADMIN);
        assertThat(confirmed).hasStatus(200);
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("RESTORATION_FAILED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("RESTORATION_REJECTED");
        assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.completable").isEqualTo(true);
        assertThat(orderStatus(order.id())).isEqualTo("CANCELED");

        String completionReason = "재고를 별도로 조정함";
        MvcTestResult completed = mvc.post().uri("/api/v1/admin/claims/{claimId}/completion", claimId)
            .header(HttpHeaders.AUTHORIZATION, bearer(2, MemberRole.OWNER)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedVersion\":" + version(order.id()) + ",\"reason\":\"" + completionReason + "\"}").exchange();

        assertThat(completed).hasStatus(200);
        assertThat(completed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
        assertThat(completed).bodyJson().extractingPath("$.dataBody.recovery.completable").isEqualTo(false);
        assertThat(completed).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(completionReason);
        MvcTestResult history = detail(claimId);
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory.length()").isEqualTo(2);
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("REFUND_CONFIRMATION");
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory[0].reason").isEqualTo(REASON);
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory[0].decidedAt").isNotNull();
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory[1].kind").isEqualTo("COMPLETION");
        assertThat(history).bodyJson().extractingPath("$.dataBody.decisionHistory[1].reason").isEqualTo(completionReason);
        assertThat(history.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
            .doesNotContain("decidedBy", "previousFailureCode", "PAYMENT_019", "PRODUCT_028");
        assertThat(jdbc.queryForList("select decided_by_member_id from orders.claim_decision where claim_id = ? order by id", Long.class, claimId))
            .containsExactly(1L, 2L);
        assertThat(jdbc.queryForList("select previous_failure_code from orders.claim_decision where claim_id = ? order by id", String.class, claimId))
            .containsExactly("PAYMENT_019", "PRODUCT_028");
        assertThat(claim(order.id())).containsEntry("status", "COMPLETED").containsEntry("decision_failure_code", "PRODUCT_028");
        assertThat(orderStatus(order.id())).isEqualTo("CANCELED");
        verify(stockRestorationPort, times(1)).restoreCancellation(anyLong(), anyLong(), any());
        verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("복원 결과 미확인(RESTORATION_UNCONFIRMED)은 종결 후보가 아니고 409 ORDER_041 이다 — 실제로 복원됐을 수 있어 다시 시도로 확인한다")
    void unconfirmedRestorationCannotBeCompleted() {
        Order order = paidOrder();
        customerCancel(order.id());
        jdbc.update("update orders.claim set status = 'RESTORATION_FAILED', failure_code = 'RESTORATION_UNCONFIRMED', next_attempt_at = null, "
            + "version = version + 1 where order_id = ? and type = 'CANCELLATION'", order.id());
        long claimId = claimId(order.id());
        long before = version(order.id());

        assertThat(detail(claimId)).bodyJson().extractingPath("$.dataBody.recovery.completable").isEqualTo(false);
        MvcTestResult result = decide("completion", claimId, before, MemberRole.OWNER);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_041");
        assertThat(version(order.id())).isEqualTo(before);
    }

    long historyCount(long orderId) {
        return jdbc.queryForObject("select count(*) from orders.order_status_history where order_id = ?", Long.class, orderId);
    }

    long decisionCount(long claimId) {
        return jdbc.queryForObject("select count(*) from orders.claim_decision where claim_id = ?", Long.class, claimId);
    }

    long orderVersion(long orderId) {
        return jdbc.queryForObject("select version from orders.orders where id = ?", Long.class, orderId);
    }

    @Test
    @DisplayName("확정의 주문 저장이 낙관락에서 지면 409 ORDER_037 이고 같은 트랜잭션의 클레임 확정 · 결정도 함께 롤백된다 — 클레임 · 주문 · 이력이 그대로다")
    void orderSaveConflictRollsBackClaimDecision() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());
        // 클레임 저장 직후 · 주문 저장 직전에 같은 트랜잭션 연결로 주문 버전을 올린다 — 주문 저장의 버전 비교가 실제로 져
        // ObjectOptimisticLockingFailureException 이 난다(스텁이 던지는 가짜 예외가 아니다). 주입된 빈은 트랜잭션 프록시라 그 안의 spy 에 건다
        doAnswer(invocation -> {
            Object saved = invocation.callRealMethod();
            jdbc.update("update orders.orders set version = version + 1 where id = ?", order.id());
            return saved;
        }).when(org.springframework.test.util.AopTestUtils.<ClaimRepositoryPort>getUltimateTargetObject(claimRepository)).update(any());

        MvcTestResult result = decide("refund-confirmation", claimId, version(order.id()), MemberRole.OWNER);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
        assertThat(claim(order.id())).isEqualTo(claimBefore).containsEntry("status", "REFUND_FAILED").containsEntry("failure_code", "PAYMENT_019")
            .containsEntry("decision_reason", null).containsEntry("decided_by_member_id", null).containsEntry("decision_failure_code", null);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(order.id())).as("같은 트랜잭션에서 올린 버전도 롤백된다").isEqualTo(orderVersionBefore);
        assertThat(decisionCount(claimId)).isZero();
        assertThat(historyCount(order.id())).isEqualTo(historyBefore);
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
        // payment 기록은 tx2 전에 끝났다 — order 만 확정하지 못한 채 037 을 그대로 낸다(같은 화면으로 다시 확정하면 payment 가 같은 기록으로 답한다, #693)
        verify(paymentCancelPort, times(1)).recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("주문 상태가 맞지 않아 닫힌 접수(ORDER_STATUS_UNEXPECTED)는 종결 후보가 아니다 — completable=false, 종결 409 ORDER_041")
    void unexpectedOrderStatusIsNotCompletable() {
        Order order = paidOrder();
        customerCancel(order.id());
        jdbc.update("update orders.claim set status = 'RESTORATION_FAILED', failure_code = 'ORDER_STATUS_UNEXPECTED', next_attempt_at = null, "
            + "version = version + 1 where order_id = ? and type = 'CANCELLATION'", order.id());
        long claimId = claimId(order.id());

        MvcTestResult detail = detail(claimId);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("ORDER_STATUS_MISMATCH");
        assertThat(detail).bodyJson().extractingPath("$.dataBody.recovery.completable").isEqualTo(false);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.recovery.retryable").isEqualTo(false);
        MvcTestResult result = decide("completion", claimId, version(order.id()), MemberRole.OWNER);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_041");
    }

    @Test
    @DisplayName("다시 시도는 되는 MANAGER 도 실제 보안 체인에서 확정 · 종결은 403 이고 클레임 · 주문이 바뀌지 않는다")
    void managerMayNotDecide() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        long before = version(order.id());

        assertThat(decide("refund-confirmation", claimId, before, MemberRole.MANAGER)).hasStatus(403);
        assertThat(decide("completion", claimId, before, MemberRole.MANAGER)).hasStatus(403);

        assertThat(version(order.id())).isEqualTo(before);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
        neverRecordsExternalRefund();
    }

    // ---- 반품 승인 · 거절 (#17 B2c-2) ----

    private static final String RETURN_REASON = "검수 결과 사용 흔적이 있어 반품 불가";

    /** 결제 완료 주문(10,000 × 2 + 배송비 3,000 = 23,000)을 배송 완료 뒤 반품 요청으로 두고 1개 변심 반품 접수(REQUESTED)를 만든다. */
    private Claim requestedReturn(Order order) {
        jdbc.update("update orders.orders set status = 'RETURN_REQUESTED', delivered_at = ?, version = version + 1 where id = ?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(3_600)), order.id());
        Claim requested = new Claim(ids.generateId(), order.id(), UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(ids.generateId(), order.itemIds().getFirst(), 1, ClaimItem.Reason.CHANGE_OF_MIND)), null, null);
        return new TransactionTemplate(transactionManager).execute(status -> claimRepository.insert(requested));
    }

    private Map<String, Object> claimRow(long claimId) {
        return jdbc.queryForMap("select status, expected_refund_amount, return_fault, restock, deduction_amount, decision_reason, version from orders.claim "
            + "where id = ?", claimId);
    }

    private MvcTestResult approveReturn(long claimId, long expectedVersion, long expectedRefund, MemberRole role) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/return-approval", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + expectedVersion + ",\"fault\":\"CUSTOMER\",\"restock\":true,"
                + "\"deductionAmount\":{\"amount\":1000,\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":" + expectedRefund + ",\"currency\":\"KRW\"}}")
            .exchange();
    }

    @Test
    @DisplayName("반품 승인 — 미리보기 금액 − 차감액으로 승인하면 같은 요청에서 환불 · 재고 복원까지 이어 완료되고 주문은 배송 완료로 돌아간다. 금액이 다르면 409 ORDER_046")
    void returnApprovalRefundsAndRestores() {
        Order order = paidOrder();
        Claim requested = requestedReturn(order);

        MvcTestResult before = detail(requested.id());
        assertThat(before).bodyJson().extractingPath("$.dataBody.returnDecision.approvable").isEqualTo(true);
        // 남는 10,000 은 무료배송 기준 미만이라 배송비 3,000 을 그대로 둔다 — 고객 귀책 23,000 − 13,000 = 10,000
        assertThat(before).bodyJson().extractingPath("$.dataBody.returnDecision.refundByFault[0].amount.amount").isEqualTo(10_000);
        assertThat(before).bodyJson().extractingPath("$.dataBody.returnDecision.reason").as("재시도 스케줄러가 켜져 있어 REFUND_NOT_OPEN 이 아니다").isNull();
        assertThat(approveReturn(requested.id(), 0, 9_000, MemberRole.STAFF)).hasStatus(403);

        MvcTestResult changed = approveReturn(requested.id(), 0, 10_000, MemberRole.MANAGER);
        assertThat(changed).hasStatus(409);
        assertThat(changed).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_046");
        assertThat(claimRow(requested.id())).containsEntry("status", "REQUESTED");

        MvcTestResult approved = approveReturn(requested.id(), 0, 9_000, MemberRole.MANAGER);

        assertThat(approved).hasStatus(200);
        assertThat(approved).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
        assertThat(approved).bodyJson().extractingPath("$.dataBody.returnApproval.fault.code").isEqualTo("CUSTOMER");
        assertThat(approved).bodyJson().extractingPath("$.dataBody.returnApproval.deduction.amount").isEqualTo(1_000);
        assertThat(approved).bodyJson().extractingPath("$.dataBody.returnDecision").isNull();
        assertThat(claimRow(requested.id())).containsEntry("status", "COMPLETED").containsEntry("return_fault", "CUSTOMER").containsEntry("restock", true)
            .hasEntrySatisfying("expected_refund_amount", amount -> assertThat(((Number) amount).longValue()).isEqualTo(9_000));
        verify(paymentCancelPort, times(1)).cancel(anyLong(), eq(requested.id()), eq(com.commercefoundry.shared.commerce.Money.of(9_000,
            com.commercefoundry.shared.commerce.CurrencyCode.KRW)));
        verify(stockRestorationPort, times(1)).restoreReturn(eq(requested.id()), anyLong(), any());
        assertThat(orderStatus(order.id())).isEqualTo("DELIVERED");
    }

    @Test
    @DisplayName("반품 거절 — 환불 · 복원 없이 REJECTED, 주문은 배송 완료로 돌아가고 ADMIN 이력에 사유가 남는다. 같은 화면으로 다시 보내면 409 ORDER_037")
    void returnRejectionSettlesOrder() {
        Order order = paidOrder();
        Claim requested = requestedReturn(order);
        String body = "{\"expectedVersion\":0,\"reason\":\"" + RETURN_REASON + "\"}";

        MvcTestResult rejected = mvc.post().uri("/api/v1/admin/claims/{claimId}/return-rejection", requested.id())
            .header(HttpHeaders.AUTHORIZATION, bearer(1, MemberRole.MANAGER)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();

        assertThat(rejected).hasStatus(200);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(RETURN_REASON);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("RETURN_REJECTION");
        assertThat(claimRow(requested.id())).containsEntry("status", "REJECTED").containsEntry("decision_reason", RETURN_REASON);
        assertThat(orderStatus(order.id())).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForMap("select from_status, changed_by_type, reason from orders.order_status_history where order_id = ? and to_status = 'DELIVERED'",
            order.id())).containsEntry("from_status", "RETURN_REQUESTED").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", RETURN_REASON);
        verify(paymentCancelPort, never()).cancel(anyLong(), anyLong(), any());
        verify(stockRestorationPort, never()).restoreReturn(anyLong(), anyLong(), any());

        MvcTestResult replay = mvc.post().uri("/api/v1/admin/claims/{claimId}/return-rejection", requested.id())
            .header(HttpHeaders.AUTHORIZATION, bearer(1, MemberRole.MANAGER)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        assertThat(replay).hasStatus(409);
        assertThat(replay).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
    }

    // ---- 결제 후 취소 거절 (#17 A4) ----

    static final String REJECTION_REASON = "결제사 화면에서 환불 없음 확인, 고객과 통화해 출고 진행";

    private void voidAnswers(PaymentCancelVoidQueryResult.Outcome outcome, String reasonCode) {
        when(paymentCancelPort.confirmNoRefund(anyLong(), anyLong(), anyLong(), any())).thenReturn(new PaymentCancelVoidQueryResult(outcome, reasonCode));
    }

    MvcTestResult rejectCancellation(long claimId, long expectedVersion, MemberRole role) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/cancellation-rejection", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + expectedVersion + ",\"reason\":\"" + REJECTION_REASON + "\"}").exchange();
    }

    long paymentIdOf(long orderId) {
        return jdbc.queryForObject("select payment_id from orders.order_payment where order_id = ? and result = 'PAID'", Long.class, orderId);
    }

    /**
     * 취소 요청 전 상태({@code before})에서 결제사가 거절한 취소를 만든다. 결제 완료 · 상품 준비중은 그 상태에서 고객이 취소하고, 제작 중은 이 컨텍스트가
     * 제작 중 취소를 열지 않아(설정 기본값) 결제 완료에서 취소한 뒤 이력의 직전 상태만 제작 중으로 바꾼다 — 거절은 주문이 아니라 이력 최신 행으로 되돌릴 상태를 정한다.
     */
    long rejectedRefundFrom(Order order, OrderStatus before) {
        if (before == OrderStatus.PREPARING) {
            jdbc.update("update orders.orders set status = 'PREPARING', version = version + 1 where id = ?", order.id());
        }
        long claimId = rejectedRefundClaim(order);
        if (before == OrderStatus.MAKING) {
            jdbc.update("update orders.order_status_history set from_status = 'MAKING' where order_id = ? and to_status = 'CANCEL_REQUESTED'", order.id());
        }
        return claimId;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = OrderStatus.class, names = {"PAID", "PREPARING", "MAKING"})
    @DisplayName("취소 거절 — 결제사가 환불 없음을 확정하면 클레임 REJECTED, 주문은 이력의 직전 상태로 돌아가고 ADMIN 이력에 사유가 남는다. 환불 · 재고 복원은 부르지 않는다")
    void cancellationRejectionRestoresPreviousStatus(OrderStatus before) {
        Order order = paidOrder();
        long claimId = rejectedRefundFrom(order, before);
        voidAnswers(PaymentCancelVoidQueryResult.Outcome.NO_REFUND_CONFIRMED, "CLAIM_REJECTED_BY_PG");
        MvcTestResult detail = detail(claimId);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.recovery.cancellationRejectable").isEqualTo(true);
        verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());

        MvcTestResult rejected = rejectCancellation(claimId, version(order.id()), MemberRole.OWNER);

        assertThat(rejected).hasStatus(200);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("NO_ACTION");
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.cancellationRejectable").isEqualTo(false);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.refundConfirmable").isEqualTo(false);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(REJECTION_REASON);
        assertThat(rejected).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("CANCELLATION_REJECTION");
        assertThat(rejected.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
            .doesNotContain("PAYMENT_019").doesNotContain("decidedBy").doesNotContain("CLAIM_REJECTED_BY_PG");
        assertThat(orderStatus(order.id())).isEqualTo(before.name());
        assertThat(jdbc.queryForMap("select to_status, changed_by_type, changed_by_id, reason from orders.order_status_history "
            + "where order_id = ? and from_status = 'CANCEL_REQUESTED'", order.id()))
            .containsEntry("to_status", before.name()).containsEntry("changed_by_type", "ADMIN").containsEntry("reason", REJECTION_REASON)
            .hasEntrySatisfying("changed_by_id", id -> assertThat(((Number) id).longValue()).isEqualTo(1L));
        assertThat(claim(order.id())).containsEntry("status", "REJECTED").containsEntry("failure_code", null).containsEntry("decision_reason", REJECTION_REASON)
            .containsEntry("decision_failure_code", "PAYMENT_019");
        verify(paymentCancelPort, times(1)).confirmNoRefund(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount());
        verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
    }

    @ParameterizedTest(name = "{0} · {1} → {3}")
    @CsvSource({
        "REFUNDED, CLAIM_REFUND_SUCCEEDED, 409, ORDER_052",
        "UNCONFIRMED, PG_LEDGER_MISMATCH, 409, ORDER_053",
        "UNCONFIRMED, PG_CHECK_UNSUPPORTED, 409, ORDER_053",
        "UNAVAILABLE, PG_UNAVAILABLE, 503, ORDER_054"
    })
    @DisplayName("기존 취소 거절의 첫 판정 — 이미 환불 · 원장 불일치 · 구조적 대조 불가 · 조회 장애는 클레임 · 주문 · 이력을 바꾸지 않는다")
    void unconfirmedNoRefundChangesNothing(PaymentCancelVoidQueryResult.Outcome outcome, String reason, int status, String code) {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        voidAnswers(outcome, reason);
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());

        MvcTestResult result = rejectCancellation(claimId, version(order.id()), MemberRole.OWNER);

        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(claim(order.id())).isEqualTo(claimBefore);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(order.id())).isEqualTo(orderVersionBefore);
        assertThat(historyCount(order.id())).isEqualTo(historyBefore);
        assertThat(decisionCount(claimId)).isZero();
        verify(paymentCancelPort, times(1)).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("취소 거절 — 결과 미확인 환불 실패(REFUND_UNCONFIRMED)는 후보가 아니다: cancellationRejectable=false, 409 ORDER_041 이고 무환불 판정을 부르지 않는다")
    void unconfirmedRefundIsNotRejectableAndNeverCallsVoid() {
        Order order = paidOrder();
        // 결제사 결과를 끝내 확인하지 못한 취소 — 주문은 취소 요청에 머물고 클레임은 재시도 상한 뒤 REFUND_UNCONFIRMED 로 닫힌 것과 같게 둔다
        when(paymentCancelPort.cancel(anyLong(), anyLong(), any())).thenReturn(PaymentCancelQueryResult.unknown());
        customerCancel(order.id());
        jdbc.update("update orders.claim set status = 'REFUND_FAILED', failure_code = 'REFUND_UNCONFIRMED', next_attempt_at = null, "
            + "version = version + 1 where order_id = ? and type = 'CANCELLATION'", order.id());
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        long claimId = claimId(order.id());
        long before = version(order.id());

        assertThat(detail(claimId)).bodyJson().extractingPath("$.dataBody.recovery.cancellationRejectable").isEqualTo(false);
        MvcTestResult result = rejectCancellation(claimId, before, MemberRole.OWNER);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_041");
        assertThat(version(order.id())).isEqualTo(before);
        verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("취소 거절 — 주문 저장이 낙관락에서 지면 409 ORDER_037 이고 같은 트랜잭션의 클레임 거절도 롤백된다 — 클레임 · 주문 · 이력이 그대로다")
    void cancellationRejectionOrderConflictRollsBackClaim() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        voidAnswers(PaymentCancelVoidQueryResult.Outcome.NO_REFUND_CONFIRMED, "CLAIM_REJECTED_BY_PG");
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());
        // 클레임 저장 직후 · 주문 저장 직전에 같은 트랜잭션 연결로 주문 버전을 올린다 — 주문 저장의 버전 비교가 실제로 진다(확정 시험과 같은 방식)
        doAnswer(invocation -> {
            Object saved = invocation.callRealMethod();
            jdbc.update("update orders.orders set version = version + 1 where id = ?", order.id());
            return saved;
        }).when(org.springframework.test.util.AopTestUtils.<ClaimRepositoryPort>getUltimateTargetObject(claimRepository)).update(any());

        MvcTestResult result = rejectCancellation(claimId, version(order.id()), MemberRole.OWNER);

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
        assertThat(claim(order.id())).isEqualTo(claimBefore).containsEntry("status", "REFUND_FAILED").containsEntry("decision_reason", null);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(order.id())).as("같은 트랜잭션에서 올린 버전도 롤백된다").isEqualTo(orderVersionBefore);
        assertThat(decisionCount(claimId)).isZero();
        assertThat(historyCount(order.id())).isEqualTo(historyBefore);
    }

    private static final PaymentCancelVoidQueryResult MANUAL_CONFIRMATION =
        new PaymentCancelVoidQueryResult(PaymentCancelVoidQueryResult.Outcome.NO_REFUND_CONFIRMED, "MANUAL_CONFIRMATION");

    @Test
    @DisplayName("수동 무환불 확정 응답 뒤 주문 롤백 — 같은 버전에서 재확정되면 한 번만 복귀하고, 이전 버전의 재전송은 payment를 부르기 전에 막힌다")
    void confirmedNoRefundRetryAfterOrderRollback() {
        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            var retry = rollBackFirstManualConfirmation(MANUAL_CONFIRMATION);
            long orderId = retry.order().id();

            assertThat(rejectCancellation(retry.claimId(), retry.expectedVersion(), MemberRole.OWNER)).hasStatus(200);
            assertRejectionConflict(rejectCancellation(retry.claimId(), retry.expectedVersion(), MemberRole.OWNER), "ORDER_037");

            assertThat(claim(orderId)).containsEntry("status", "REJECTED").containsEntry("decision_reason", REJECTION_REASON);
            assertThat(version(orderId)).isEqualTo(retry.expectedVersion() + 1);
            assertThat(orderVersion(orderId)).isEqualTo(retry.orderVersionBefore() + 1);
            assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
            assertThat(decisionCount(retry.claimId())).isEqualTo(1);
            assertThat(historyCount(orderId)).isEqualTo(retry.historyBefore() + 1);
            assertThat(jdbc.queryForMap("select to_status, changed_by_type, reason from orders.order_status_history "
                + "where order_id = ? and from_status = 'CANCEL_REQUESTED'", orderId))
                .containsEntry("to_status", "PREPARING").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", REJECTION_REASON);
            String auditPrefix = "action=CLAIM_CANCELLATION_REJECT actorMemberId=1 target=claim:" + retry.claimId() + " result=";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).filteredOn(message -> message.startsWith(auditPrefix))
                .containsExactly(auditPrefix + "FAILURE", auditPrefix + "SUCCESS", auditPrefix + "FAILURE");
            verifyNoRefundRetryCalls(retry);
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @ParameterizedTest(name = "{1} → {2}")
    @CsvSource({
        "REFUNDED, CLAIM_REFUNDED_EXTERNALLY, ORDER_052",
        "UNCONFIRMED, OTHER_CANCEL_PENDING, ORDER_053",
        "UNCONFIRMED, OTHER_CANCEL_SETTLING, ORDER_053",
        "UNCONFIRMED, LOCAL_LEDGER_MISMATCH, ORDER_053"
    })
    @DisplayName("수동 무환불 확정 응답 뒤 주문 롤백 — 같은 버전의 재처리는 이전 확정을 재사용하지 않고 현재 payment 판정을 따른다")
    void changedNoRefundResultBlocksRetryAfterOrderRollback(PaymentCancelVoidQueryResult.Outcome outcome, String reason, String errorCode) {
        var retry = rollBackFirstManualConfirmation(new PaymentCancelVoidQueryResult(outcome, reason));

        assertRejectionConflict(rejectCancellation(retry.claimId(), retry.expectedVersion(), MemberRole.OWNER), errorCode);

        assertRejectionRolledBack(retry);
        verifyNoRefundRetryCalls(retry);
    }

    private CancellationRejectionRetry rollBackFirstManualConfirmation(PaymentCancelVoidQueryResult retryResult) {
        Order order = paidOrder();
        long orderId = order.id();
        long claimId = rejectedRefundFrom(order, OrderStatus.PREPARING);
        var retry = new CancellationRejectionRetry(order, claimId, version(orderId), claim(orderId), orderVersion(orderId), historyCount(orderId),
            new ArrayList<>());
        // A4 포트 대역으로 #1071 응답 결과를 흉내 낸다. 요청은 기존 어드민 취소 거절 경로로 보낸다.
        doAnswer(invocation -> {
            retry.paymentTransactions().add(TransactionSynchronizationManager.isActualTransactionActive());
            return retry.paymentTransactions().size() == 1 ? MANUAL_CONFIRMATION : retryResult;
        }).when(paymentCancelPort).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
        // 첫 클레임 저장 뒤 실제 주문 버전 비교를 실패시킨다. 같은 트랜잭션의 변경이 함께 롤백되고 두 번째 저장은 정상 경로를 쓴다.
        doAnswer(invocation -> {
            Object saved = invocation.callRealMethod();
            jdbc.update("update orders.orders set version = version + 1 where id = ?", orderId);
            return saved;
        }).doCallRealMethod().when(AopTestUtils.<ClaimRepositoryPort>getUltimateTargetObject(claimRepository)).update(any());

        assertRejectionConflict(rejectCancellation(claimId, retry.expectedVersion(), MemberRole.OWNER), "ORDER_037");
        assertThat(retry.paymentTransactions()).containsExactly(false);
        assertRejectionRolledBack(retry);
        return retry;
    }

    static void assertRejectionConflict(MvcTestResult result, String errorCode) {
        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(errorCode);
    }

    private void assertRejectionRolledBack(CancellationRejectionRetry retry) {
        long orderId = retry.order().id();
        assertThat(claim(orderId)).isEqualTo(retry.claimBefore());
        assertThat(orderStatus(orderId)).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(orderId)).isEqualTo(retry.orderVersionBefore());
        assertThat(historyCount(orderId)).isEqualTo(retry.historyBefore());
        assertThat(decisionCount(retry.claimId())).isZero();
    }

    private void verifyNoRefundRetryCalls(CancellationRejectionRetry retry) {
        Order order = retry.order();
        assertThat(retry.paymentTransactions()).containsExactly(false, false);
        verify(paymentCancelPort, times(2)).confirmNoRefund(paymentIdOf(order.id()), order.id(), retry.claimId(), order.quote().totalAmount());
        verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any()); // 최초 환불 실패 픽스처에서만 호출된다.
        neverRecordsExternalRefund();
        verifyNoInteractions(stockRestorationPort);
    }

    private record CancellationRejectionRetry(Order order, long claimId, long expectedVersion, Map<String, Object> claimBefore,
        long orderVersionBefore, long historyBefore, List<Boolean> paymentTransactions) {
    }

    @Test
    @DisplayName("취소 거절 — 같은 화면으로 다시 보내면 409 ORDER_037 이고 무환불 판정을 다시 부르지 않는다. 거절된 접수는 다시 시도 038 · 환불 확정 041 이다")
    void rejectedCancellationIsFinal() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        voidAnswers(PaymentCancelVoidQueryResult.Outcome.NO_REFUND_CONFIRMED, "CLAIM_REJECTED_BY_PG");
        long seen = version(order.id());
        assertThat(rejectCancellation(claimId, seen, MemberRole.ADMIN)).hasStatus(200);

        MvcTestResult replay = rejectCancellation(claimId, seen, MemberRole.ADMIN);
        assertThat(replay).hasStatus(409);
        assertThat(replay).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
        verify(paymentCancelPort, times(1)).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());

        long now = version(order.id());
        MvcTestResult retry = mvc.post().uri("/api/v1/admin/claims/{claimId}/retries", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + now + "}").exchange();
        assertThat(retry).hasStatus(409);
        assertThat(retry).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_038");
        MvcTestResult confirm = decide("refund-confirmation", claimId, now, MemberRole.OWNER);
        assertThat(confirm).hasStatus(409);
        assertThat(confirm).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_041");
        // 거절된 접수는 확정 후보가 아니다 — payment 에 외부 확인 환불을 기록하지 않는다(tx1 에서 막힌다, #693)
        neverRecordsExternalRefund();
        MvcTestResult again = rejectCancellation(claimId, now, MemberRole.OWNER);
        assertThat(again).hasStatus(409);
        assertThat(again).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_041");
        assertThat(claim(order.id())).containsEntry("status", "REJECTED");
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        verify(paymentCancelPort, times(1)).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("취소 거절 — 반품 거절 · 다시 시도는 되는 MANAGER 도 실제 보안 체인에서 403 이고 무환불 판정 · 클레임 · 주문이 그대로다")
    void managerMayNotRejectCancellation() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        long before = version(order.id());

        assertThat(rejectCancellation(claimId, before, MemberRole.MANAGER)).hasStatus(403);
        assertThat(rejectCancellation(claimId, before, MemberRole.STAFF)).hasStatus(403);

        assertThat(version(order.id())).isEqualTo(before);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
    }

    // ---- '환불 없음' 수동 확정 (#795) ----

    /** 앞 공백 · 끝 전각 공백을 일부러 넣는다 — 다듬지 않고 payment 메모 · 결정 사유 · 이력 사유에 같은 문자열로 남는지 본다. */
    static final String NO_REFUND_MEMO = " 결제사 관리자 화면에서 이 취소의 환불 내역 없음 확인\u3000";
    /** 로그 · 감사 · 응답에 메모 원문이 새지 않았는지 찾을 때 쓰는 메모의 한 조각. */
    static final String NO_REFUND_MEMO_FRAGMENT = "이 취소의 환불 내역 없음 확인";

    /** 수동 봉인을 부를 때마다 본 "실제 트랜잭션 진행 중" 여부 — Answer 안 단언이 MVC 처리에 묻혀도 시험 본문에서 다시 본다. */
    final List<Boolean> transactionActiveOnManualSeal = new ArrayList<>();

    /** 재요청은 메모를 바꾸지 않고 같은 본문을 보낸다 — 같은 버전이면 바이트까지 같다. */
    static String noRefundConfirmationBody(long expectedVersion) {
        return "{\"expectedVersion\":" + expectedVersion + ",\"reason\":\"" + NO_REFUND_MEMO + "\",\"evidenceSource\":\"PG_CONSOLE\","
            + "\"irreversibleAcknowledged\":true}";
    }

    MvcTestResult confirmNoRefund(long claimId, long expectedVersion, MemberRole role) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/no-refund-confirmation", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON).content(noRefundConfirmationBody(expectedVersion)).exchange();
    }

    void manualNoRefundEnabled() {
        doReturn(true).when(manualNoRefundProperties).enabled();
    }

    /** 수동 봉인 스텁 — 부를 때마다 트랜잭션 밖인지 기록하고 주어진 답을 차례로 낸다(마지막 답을 되풀이). */
    private void manualSealAnswers(PaymentManualNoRefundQueryResult... results) {
        doAnswer(invocation -> {
            transactionActiveOnManualSeal.add(TransactionSynchronizationManager.isActualTransactionActive());
            return results[Math.min(transactionActiveOnManualSeal.size(), results.length) - 1];
        }).when(paymentCancelPort).confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
    }

    void neverSealsManually() {
        verify(paymentCancelPort, never()).confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
    }

    /** 시험 동안 모든 로그를 루트에서 모은다(감사 {@code admin.audit} 도 루트로 올라온다) — 메모 원문이 어디에도 남지 않는지 본다. */
    static ListAppender<ILoggingEvent> captureAllLogs() {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(appender);
        return appender;
    }

    static void release(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(appender);
        appender.stop();
    }

    static List<String> noRefundAudits(ListAppender<ILoggingEvent> logs, long claimId) {
        String prefix = "action=CLAIM_NO_REFUND_CONFIRM actorMemberId=1 target=claim:" + claimId + " result=";
        return logs.list.stream().filter(event -> AdminAuditLog.LOGGER_NAME.equals(event.getLoggerName())).map(ILoggingEvent::getFormattedMessage)
            .filter(message -> message.startsWith(prefix)).map(message -> message.substring(prefix.length())).toList();
    }

    static void noMemoIn(ListAppender<ILoggingEvent> logs) {
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).as("메모 원문은 로그 · 감사에 남기지 않는다")
            .noneMatch(message -> message.contains(NO_REFUND_MEMO_FRAGMENT));
    }

    @Test
    @DisplayName("수동 확정 — 대표가 보내면 payment 수동 봉인(트랜잭션 밖 · 저장된 값 · 메모 원문)이 확정한 뒤 클레임 REJECTED, 주문은 직전 상태, ADMIN 이력 · 결정 사유에 "
        + "같은 메모가 남고 성공 감사 한 줄이다. 일반 무환불 판정 · 환불 · 재고 복원은 부르지 않고, 같은 화면 재전송은 409 ORDER_037 이다 (#795)")
    void ownerConfirmsNoRefundAndRejectsCancellation() {
        manualNoRefundEnabled();
        Order order = paidOrder();
        long claimId = rejectedRefundFrom(order, OrderStatus.PREPARING);
        manualSealAnswers(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION"));
        long seen = version(order.id());
        ListAppender<ILoggingEvent> logs = captureAllLogs();
        try {
            MvcTestResult confirmed = confirmNoRefund(claimId, seen, MemberRole.OWNER);

            assertThat(confirmed).hasStatus(200);
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.cancellationRejectable").isEqualTo(false);
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(NO_REFUND_MEMO);
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.decisionHistory.length()").isEqualTo(1);
            assertThat(confirmed).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("CANCELLATION_REJECTION");
            assertThat(confirmed.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
                .doesNotContain("MANUAL_CONFIRMATION", "decidedBy", "PAYMENT_019", "sealed", "PG_CONSOLE");
            assertThat(orderStatus(order.id())).isEqualTo("PREPARING");
            assertThat(jdbc.queryForMap("select to_status, changed_by_type, changed_by_id, reason from orders.order_status_history "
                + "where order_id = ? and from_status = 'CANCEL_REQUESTED'", order.id()))
                .containsEntry("to_status", "PREPARING").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", NO_REFUND_MEMO)
                .hasEntrySatisfying("changed_by_id", id -> assertThat(((Number) id).longValue()).isEqualTo(1L));
            assertThat(claim(order.id())).containsEntry("status", "REJECTED").containsEntry("failure_code", null).containsEntry("decision_reason", NO_REFUND_MEMO)
                .containsEntry("decision_failure_code", "PAYMENT_019");
            assertThat(jdbc.queryForList("select kind, decided_by_member_id, reason from orders.claim_decision where claim_id = ?", claimId))
                .singleElement().satisfies(decision -> assertThat(decision).containsEntry("kind", "CANCELLATION_REJECTION").containsEntry("reason", NO_REFUND_MEMO)
                    .hasEntrySatisfying("decided_by_member_id", id -> assertThat(((Number) id).longValue()).isEqualTo(1L)));
            // 포트 인자는 저장된 값이다 — 결제 아이디 · 주문 · 클레임 · 접수 금액은 클레임에서, 실행자는 JWT 에서, 출처 · 메모는 본문 그대로
            verify(paymentCancelPort, times(1)).confirmNoRefundManually(paymentIdOf(order.id()), order.id(), claimId, order.quote().totalAmount(), 1L,
                ManualNoRefundSource.PG_CONSOLE, NO_REFUND_MEMO);
            assertThat(transactionActiveOnManualSeal).containsExactly(false);
            verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
            neverRecordsExternalRefund();
            verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any()); // 최초 환불 실패 픽스처에서만 호출된다
            verifyNoInteractions(stockRestorationPort);
            assertThat(noRefundAudits(logs, claimId)).containsExactly("SUCCESS");

            MvcTestResult replay = confirmNoRefund(claimId, seen, MemberRole.OWNER);
            assertRejectionConflict(replay, "ORDER_037");
            verify(paymentCancelPort, times(1)).confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
            assertThat(decisionCount(claimId)).isEqualTo(1);
            noMemoIn(logs);
        } finally {
            release(logs);
        }
    }

    @Test
    @DisplayName("수동 확정 — 취소 거절은 되는 대표와 달리 MANAGER · STAFF 는 실제 보안 체인에서 403 이고 payment 수동 봉인 · 클레임 · 주문이 그대로다 (#795)")
    void managerAndStaffMayNotConfirmNoRefund() {
        manualNoRefundEnabled();
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        long before = version(order.id());

        assertThat(confirmNoRefund(claimId, before, MemberRole.MANAGER)).hasStatus(403);
        assertThat(confirmNoRefund(claimId, before, MemberRole.STAFF)).hasStatus(403);

        assertThat(version(order.id())).isEqualTo(before);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        neverSealsManually();
        verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("수동 확정 — 플래그가 꺼져 있으면(기본값) 503 ORDER_081 이고 payment 를 부르지 않으며 클레임 · 주문 · 이력이 그대로, 실패 감사 한 줄이다 (#795)")
    void disabledNoRefundConfirmationChangesNothing() {
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());
        ListAppender<ILoggingEvent> logs = captureAllLogs();
        try {
            MvcTestResult result = confirmNoRefund(claimId, version(order.id()), MemberRole.OWNER);

            assertThat(result).hasStatus(503);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_081");
            assertThat(claim(order.id())).isEqualTo(claimBefore);
            assertThat(orderVersion(order.id())).isEqualTo(orderVersionBefore);
            assertThat(historyCount(order.id())).isEqualTo(historyBefore);
            assertThat(decisionCount(claimId)).isZero();
            neverSealsManually();
            assertThat(noRefundAudits(logs, claimId)).containsExactly("FAILURE");
            noMemoIn(logs);
        } finally {
            release(logs);
        }
    }

    static Stream<Arguments> unsealedNoRefundAnswers() {
        return Stream.of(
            Arguments.of(PaymentManualNoRefundQueryResult.refunded("CLAIM_REFUNDED_EXTERNALLY"), 409, "ORDER_052", "환불"),
            Arguments.of(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.EVIDENCE_CONFLICT, "PAYMENT_019"), 409, "ORDER_079",
                "처음 확정한 대표가 같은 메모로"),
            Arguments.of(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.PG_VERIFIABLE, "PG_CHECK_SUPPORTED", false), 409, "ORDER_079",
                "일반 '결제 후 취소 거절'"),
            Arguments.of(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "LOCAL_LEDGER_MISMATCH", true), 409,
                "ORDER_079", "환불 재요청을 막는 기록"),
            Arguments.of(PaymentManualNoRefundQueryResult.unavailable("TRANSPORT_FAILURE"), 503, "ORDER_080", "같은 내용으로"));
    }

    @ParameterizedTest(name = "{0} → {1} {2}")
    @MethodSource("unsealedNoRefundAnswers")
    @DisplayName("수동 확정 — payment 가 봉인을 확정하지 않으면(이미 환불 052 · 미확정 079 · 확인 불가 080) 업무 안내만 내고 사유 코드 · 메모는 응답에 없으며 클레임 · 주문 · 이력이 "
        + "그대로다 (#795)")
    void unsealedNoRefundChangesNothing(PaymentManualNoRefundQueryResult answer, int status, String code, String guidance) {
        manualNoRefundEnabled();
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        manualSealAnswers(answer);
        Map<String, Object> claimBefore = claim(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());

        MvcTestResult result = confirmNoRefund(claimId, version(order.id()), MemberRole.OWNER);

        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").asString().contains(guidance);
        assertThat(result.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
            .doesNotContain(answer.reasonCode(), NO_REFUND_MEMO_FRAGMENT, "EVIDENCE_CONFLICT", "근거 충돌");
        assertThat(claim(order.id())).isEqualTo(claimBefore);
        assertThat(orderStatus(order.id())).isEqualTo("CANCEL_REQUESTED");
        assertThat(orderVersion(order.id())).isEqualTo(orderVersionBefore);
        assertThat(historyCount(order.id())).isEqualTo(historyBefore);
        assertThat(decisionCount(claimId)).isZero();
        verify(paymentCancelPort, times(1)).confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
        assertThat(transactionActiveOnManualSeal).containsExactly(false);
        verifyNoInteractions(stockRestorationPort);
    }

    @Test
    @DisplayName("수동 확정 — 포트가 결과 대신 예외를 던져도(Feign 밖 예외) 503 ORDER_080 이고 예외 메시지 · 메모는 응답 · 로그에 없다 (#795)")
    void manualSealExceptionIsUnavailable() {
        manualNoRefundEnabled();
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        Map<String, Object> claimBefore = claim(order.id());
        doThrow(new IllegalStateException("unexpected " + NO_REFUND_MEMO)).when(paymentCancelPort)
            .confirmNoRefundManually(anyLong(), anyLong(), anyLong(), any(), anyLong(), any(), any());
        ListAppender<ILoggingEvent> logs = captureAllLogs();
        try {
            MvcTestResult result = confirmNoRefund(claimId, version(order.id()), MemberRole.OWNER);

            assertThat(result).hasStatus(503);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_080");
            assertThat(result.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8)
                .doesNotContain(NO_REFUND_MEMO_FRAGMENT, "IllegalStateException", "unexpected");
            assertThat(claim(order.id())).isEqualTo(claimBefore);
            assertThat(decisionCount(claimId)).isZero();
            assertThat(noRefundAudits(logs, claimId)).containsExactly("FAILURE");
            noMemoIn(logs);
        } finally {
            release(logs);
        }
    }

    @Test
    @DisplayName("수동 확정 — 봉인 뒤 거절 기록(tx2)이 낙관락에서 지면 409 ORDER_037 · 전부 롤백이고, 같은 버전 · 같은 메모로 다시 보내면 payment 를 같은 인자로 한 번 더 "
        + "부르고 거절이 한 번만 기록된다 (#795)")
    void sealedButUnrecordedRejectionConvergesWithSameMemo() {
        manualNoRefundEnabled();
        Order order = paidOrder();
        long orderId = order.id();
        long claimId = rejectedRefundFrom(order, OrderStatus.PREPARING);
        long seen = version(orderId);
        Map<String, Object> claimBefore = claim(orderId);
        long orderVersionBefore = orderVersion(orderId);
        long historyBefore = historyCount(orderId);
        manualSealAnswers(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION"));
        // 첫 클레임 저장 뒤 실제 주문 버전 비교를 실패시킨다 — 같은 트랜잭션의 변경이 함께 롤백되고 두 번째 저장은 정상 경로를 쓴다
        doAnswer(invocation -> {
            Object saved = invocation.callRealMethod();
            jdbc.update("update orders.orders set version = version + 1 where id = ?", orderId);
            return saved;
        }).doCallRealMethod().when(AopTestUtils.<ClaimRepositoryPort>getUltimateTargetObject(claimRepository)).update(any());
        ListAppender<ILoggingEvent> logs = captureAllLogs();
        try {
            assertRejectionConflict(confirmNoRefund(claimId, seen, MemberRole.OWNER), "ORDER_037");
            assertThat(claim(orderId)).isEqualTo(claimBefore);
            assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore);
            assertThat(historyCount(orderId)).isEqualTo(historyBefore);
            assertThat(decisionCount(claimId)).isZero();

            MvcTestResult retried = confirmNoRefund(claimId, seen, MemberRole.OWNER);

            assertThat(retried).hasStatus(200);
            assertThat(retried).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("REJECTED");
            assertThat(orderStatus(orderId)).isEqualTo("PREPARING");
            assertThat(orderVersion(orderId)).isEqualTo(orderVersionBefore + 1);
            assertThat(historyCount(orderId)).isEqualTo(historyBefore + 1);
            assertThat(decisionCount(claimId)).isEqualTo(1);
            verify(paymentCancelPort, times(2)).confirmNoRefundManually(paymentIdOf(orderId), orderId, claimId, order.quote().totalAmount(), 1L,
                ManualNoRefundSource.PG_CONSOLE, NO_REFUND_MEMO);
            assertThat(transactionActiveOnManualSeal).containsExactly(false, false);
            assertThat(noRefundAudits(logs, claimId)).containsExactly("FAILURE", "SUCCESS");
            assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.startsWith("cancellation no refund sealed in payment but rejection not recorded. claimId=" + claimId));
            noMemoIn(logs);
            verifyNoInteractions(stockRestorationPort);
        } finally {
            release(logs);
        }
    }

    @ParameterizedTest(name = "수동 확정 {0} → {1}")
    @CsvSource({"true, ORDER_078", "false, ORDER_053"})
    @DisplayName("일반 취소 거절 — payment 가 결제사 조회로 확인할 수 없는 결제(PG_CHECK_UNSUPPORTED → UNVERIFIABLE)라고 답하면 수동 확정이 켜졌을 때만 409 ORDER_078 "
        + "(수동 확정 안내), 꺼졌으면 기존 409 ORDER_053 이고 아무것도 바뀌지 않는다 (#795)")
    void unverifiableGeneralRejectionGuidesToManualConfirmation(boolean manualConfirmationEnabled, String code) {
        if (manualConfirmationEnabled) {
            manualNoRefundEnabled();
        }
        Order order = paidOrder();
        long claimId = rejectedRefundClaim(order);
        voidAnswers(PaymentCancelVoidQueryResult.Outcome.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED");
        Map<String, Object> claimBefore = claim(order.id());

        MvcTestResult result = rejectCancellation(claimId, version(order.id()), MemberRole.OWNER);

        assertRejectionConflict(result, code);
        assertThat(result.getResponse().getContentAsByteArray()).asString(java.nio.charset.StandardCharsets.UTF_8).doesNotContain("PG_CHECK_UNSUPPORTED");
        assertThat(claim(order.id())).isEqualTo(claimBefore);
        assertThat(decisionCount(claimId)).isZero();
        verify(paymentCancelPort, times(1)).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
        neverSealsManually();
    }

    // ---- 주문 정리 (#695 PR-3) ----

    private MvcTestResult previewSettlement(long claimId, MemberRole role) {
        return mvc.get().uri("/api/v1/admin/claims/{claimId}/order-settlement", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role)).exchange();
    }

    private MvcTestResult settleOrder(long claimId, long expectedVersion, String expectedOrderStatus, String expectedAction, MemberRole role) {
        return mvc.post().uri("/api/v1/admin/claims/{claimId}/order-settlement", claimId).header(HttpHeaders.AUTHORIZATION, bearer(1, role))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + expectedVersion + ",\"expectedOrderStatus\":\"" + expectedOrderStatus
                + "\",\"expectedAction\":\"" + expectedAction + "\",\"reason\":\"" + REASON + "\"}").exchange();
    }

    @Test
    @DisplayName("주문 정리 — 환불 뒤 주문이 결제 완료로 바뀌어 멈춘 취소를 미리보기 값 그대로 보내면 결제사를 다시 부르지 않고 주문 취소 완료(ADMIN 이력 · 사유) → "
        + "재고 복원까지 이어 COMPLETED 이고, 같은 화면의 재전송은 409 ORDER_037 이다 (#695 PR-3)")
    void orderSettlementCancelsOrderAndRestoresStock() {
        Order order = paidOrder();
        // 환불이 나가는 사이 엔진 밖 변경(운영 SQL)으로 주문이 결제 완료가 됐다 — 환불 기록이 주문을 정리하지 못하고 RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED) 로 닫는다
        doAnswer(invocation -> {
            jdbc.update("update orders.orders set status = 'PAID', version = version + 1 where id = ?", order.id());
            return PaymentCancelQueryResult.succeeded();
        }).when(paymentCancelPort).cancel(anyLong(), anyLong(), any());
        customerCancel(order.id());
        assertThat(claim(order.id())).containsEntry("status", "RESTORATION_FAILED").containsEntry("failure_code", "ORDER_STATUS_UNEXPECTED");
        assertThat(orderStatus(order.id())).isEqualTo("PAID");
        long claimId = claimId(order.id());
        long seen = version(order.id());
        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            // MANAGER 는 다시 시도 · 반품 결정은 되지만 주문 정리는 미리보기 · 실행 모두 403 이다
            assertThat(previewSettlement(claimId, MemberRole.MANAGER)).hasStatus(403);
            assertThat(settleOrder(claimId, seen, "PAID", "CANCEL_ORDER", MemberRole.MANAGER)).hasStatus(403);

            MvcTestResult preview = previewSettlement(claimId, MemberRole.OWNER);
            assertThat(preview).hasStatus(200);
            assertThat(preview.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.claimId").isEqualTo(String.valueOf(claimId));
            assertThat(preview).bodyJson().extractingPath("$.dataBody.version").isEqualTo((int) seen);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.settleable").isEqualTo(true);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.blocker").isNull();
            assertThat(preview).bodyJson().extractingPath("$.dataBody.action.code").isEqualTo("CANCEL_ORDER");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.orderStatus.code").isEqualTo("PAID");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.nextOrderStatus.code").isEqualTo("CANCELED");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.restoresStock").isEqualTo(true);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.matched").isEqualTo(true);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.paid.amount").isEqualTo((int) order.quote().totalAmount().amount());
            assertThat(version(order.id())).as("미리보기는 아무것도 바꾸지 않는다").isEqualTo(seen);

            MvcTestResult settled = settleOrder(claimId, seen, "PAID", "CANCEL_ORDER", MemberRole.OWNER);

            assertThat(settled).hasStatus(200);
            assertThat(settled).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
            assertThat(settled).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("NO_ACTION");
            assertThat(settled).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(REASON);
            assertThat(settled).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("ORDER_SETTLEMENT");
            assertThat(settled).bodyJson().extractingPath("$.dataBody.decisionHistory.length()").isEqualTo(1);
            assertThat(orderStatus(order.id())).isEqualTo("CANCELED");
            assertThat(jdbc.queryForMap("select from_status, changed_by_type, reason from orders.order_status_history where order_id = ? and to_status = 'CANCELED'",
                order.id())).containsEntry("from_status", "PAID").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", REASON);
            assertThat(claim(order.id())).containsEntry("decision_failure_code", "ORDER_STATUS_UNEXPECTED").containsEntry("failure_code", null);
            // 새 환불은 없다 — 결제 취소는 처음 고객 취소의 한 번뿐이고 payment 기록도 부르지 않는다. 재고는 커밋 뒤 한 번 되돌린다
            verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
            neverRecordsExternalRefund();
            verify(stockRestorationPort, times(1)).restoreCancellation(eq(claimId), anyLong(), any());

            MvcTestResult replay = settleOrder(claimId, seen, "PAID", "CANCEL_ORDER", MemberRole.OWNER);
            assertThat(replay).hasStatus(409);
            assertThat(replay).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_037");
            verify(stockRestorationPort, times(1)).restoreCancellation(anyLong(), anyLong(), any());

            String viewPrefix = "action=CLAIM_ORDER_SETTLEMENT_VIEW actorMemberId=1 target=claim:" + claimId + " result=";
            String settlePrefix = "action=CLAIM_ORDER_SETTLE actorMemberId=1 target=claim:" + claimId + " result=";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).filteredOn(message -> message.startsWith(viewPrefix))
                .containsExactly(viewPrefix + "SUCCESS");
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).filteredOn(message -> message.startsWith(settlePrefix))
                .containsExactly(settlePrefix + "SUCCESS", settlePrefix + "FAILURE");
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).noneMatch(message -> message.contains(REASON));
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    @DisplayName("주문 정리 — 환불 뒤 주문이 출고(배송 중)돼 멈춘 취소는 CLOSE_WITHOUT_RESTOCK 이고, 미리보기 값 그대로 보내면 주문 · 재고는 그대로 둔 채 결제사를 다시 "
        + "부르지 않고 COMPLETED 로 닫는다 — 재고 복원은 부르지 않는다 (#695 PR-3)")
    void orderSettlementClosesShippedOrderWithoutRestock() {
        Order order = paidOrder();
        // 환불이 나가는 사이 엔진 밖 변경(운영 SQL)으로 주문이 출고됐다(배송 중 + 출고 시각) — 환불 기록이 주문을 정리하지 못하고
        // RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED) 로 닫는다. 결제 기록은 위 취소 완료 정리와 같다(전액 결제 · 전액 환불이라 돈 대조가 맞는다)
        doAnswer(invocation -> {
            jdbc.update("update orders.orders set status = 'SHIPPING', shipped_at = ?, version = version + 1 where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), order.id());
            return PaymentCancelQueryResult.succeeded();
        }).when(paymentCancelPort).cancel(anyLong(), anyLong(), any());
        customerCancel(order.id());
        assertThat(claim(order.id())).containsEntry("status", "RESTORATION_FAILED").containsEntry("failure_code", "ORDER_STATUS_UNEXPECTED");
        assertThat(orderStatus(order.id())).isEqualTo("SHIPPING");
        long claimId = claimId(order.id());
        long seen = version(order.id());
        long orderVersionBefore = orderVersion(order.id());
        long historyBefore = historyCount(order.id());
        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            MvcTestResult preview = previewSettlement(claimId, MemberRole.OWNER);
            assertThat(preview).hasStatus(200);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.version").isEqualTo((int) seen);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.settleable").isEqualTo(true);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.blocker").isNull();
            assertThat(preview).bodyJson().extractingPath("$.dataBody.action.code").isEqualTo("CLOSE_WITHOUT_RESTOCK");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.orderStatus.code").isEqualTo("SHIPPING");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.nextOrderStatus.code").isEqualTo("SHIPPING");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.restoresStock").isEqualTo(false);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.notices.length()").isEqualTo(1);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.notices[0].code").isEqualTo("RETRIEVE_SHIPPED_GOODS");
            assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.matched").isEqualTo(true);
            assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.paid.amount").isEqualTo((int) order.quote().totalAmount().amount());
            assertThat(version(order.id())).as("미리보기는 아무것도 바꾸지 않는다").isEqualTo(seen);

            // 실행 요청은 미리보기의 version · orderStatus.code · action.code 를 그대로 보낸다
            String previewOrderStatus = jsonString(preview, "$.dataBody.orderStatus.code");
            String previewAction = jsonString(preview, "$.dataBody.action.code");
            MvcTestResult settled = settleOrder(claimId, seen, previewOrderStatus, previewAction, MemberRole.OWNER);

            assertThat(settled).hasStatus(200);
            assertThat(settled).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
            assertThat(settled).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("NO_ACTION");
            assertThat(settled).bodyJson().extractingPath("$.dataBody.recovery.lastDecision.reason").isEqualTo(REASON);
            assertThat(settled).bodyJson().extractingPath("$.dataBody.decisionHistory.length()").isEqualTo(1);
            assertThat(settled).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("ORDER_SETTLEMENT");
            // 출고된 주문은 상태 · 버전 · 이력 모두 그대로다 — 클레임만 닫힌다
            assertThat(orderStatus(order.id())).isEqualTo("SHIPPING");
            assertThat(orderVersion(order.id())).isEqualTo(orderVersionBefore);
            assertThat(historyCount(order.id())).isEqualTo(historyBefore);
            assertThat(claim(order.id())).containsEntry("status", "COMPLETED").containsEntry("decision_reason", REASON)
                .containsEntry("decision_failure_code", "ORDER_STATUS_UNEXPECTED").containsEntry("failure_code", null);
            assertThat(jdbc.queryForList("select kind from orders.claim_decision where claim_id = ?", String.class, claimId))
                .containsExactly("ORDER_SETTLEMENT");
            // 새 환불은 없다 — 결제 취소는 처음 고객 취소의 한 번뿐이고 payment 기록 · 무환불 판정도 부르지 않는다. 재고 복원은 한 번도 부르지 않는다
            verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
            neverRecordsExternalRefund();
            verify(paymentCancelPort, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
            verifyNoInteractions(stockRestorationPort);

            String settlePrefix = "action=CLAIM_ORDER_SETTLE actorMemberId=1 target=claim:" + claimId + " result=";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).filteredOn(message -> message.startsWith(settlePrefix))
                .containsExactly(settlePrefix + "SUCCESS");
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).noneMatch(message -> message.contains(REASON));
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    @DisplayName("주문 정리 — 반품 승인의 환불이 나가는 사이 주문이 배송 완료로 바뀌어 멈춘 전 수량 반품을 미리보기 값 그대로 보내면 결제사를 다시 부르지 않고 "
        + "반품 완료(ADMIN 이력 · 사유) → 승인 기록대로 재고 복원까지 이어 COMPLETED 다 (#695 PR-4)")
    void orderSettlementCompletesReturn() {
        Order order = paidOrder();
        jdbc.update("update orders.orders set status = 'RETURN_REQUESTED', delivered_at = ?, version = version + 1 where id = ?",
            java.sql.Timestamp.from(Instant.now().minusSeconds(3_600)), order.id());
        Claim requested = new TransactionTemplate(transactionManager).execute(status -> claimRepository.insert(new Claim(ids.generateId(), order.id(),
            UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(ids.generateId(), order.itemIds().getFirst(), 2, ClaimItem.Reason.CHANGE_OF_MIND)), null, null)));
        // 전 수량 반품은 결제 총액(23,000)을 모두 돌려준다 — 차감 1,000 을 뺀 22,000 이 환불액이다
        assertThat(detail(requested.id())).bodyJson().extractingPath("$.dataBody.returnDecision.refundByFault[0].amount.amount").isEqualTo(23_000);
        // 환불이 나가는 사이 엔진 밖 변경(운영 SQL)으로 주문이 배송 완료가 됐다 — 환불 기록이 주문을 정리하지 못하고 RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED) 로 닫는다
        doAnswer(invocation -> {
            jdbc.update("update orders.orders set status = 'DELIVERED', version = version + 1 where id = ?", order.id());
            return PaymentCancelQueryResult.succeeded();
        }).when(paymentCancelPort).cancel(anyLong(), anyLong(), any());
        assertThat(approveReturn(requested.id(), 0, 22_000, MemberRole.MANAGER)).hasStatus(200);
        assertThat(jdbc.queryForMap("select status, failure_code from orders.claim where id = ?", requested.id()))
            .containsEntry("status", "RESTORATION_FAILED").containsEntry("failure_code", "ORDER_STATUS_UNEXPECTED");
        verify(stockRestorationPort, never()).restoreReturn(anyLong(), anyLong(), any());
        long seen = ((Number) claimRow(requested.id()).get("version")).longValue();

        MvcTestResult preview = previewSettlement(requested.id(), MemberRole.OWNER);
        assertThat(preview).hasStatus(200);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.settleable").isEqualTo(true);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.action.code").isEqualTo("COMPLETE_RETURN");
        assertThat(preview).bodyJson().extractingPath("$.dataBody.orderStatus.code").isEqualTo("DELIVERED");
        assertThat(preview).bodyJson().extractingPath("$.dataBody.nextOrderStatus.code").isEqualTo("RETURNED");
        assertThat(preview).bodyJson().extractingPath("$.dataBody.restoresStock").isEqualTo(true);
        // 재고로 되돌리는 반품은 손으로 이미 넣은 수량이 없는지 확인하라는 안내 하나뿐이다 — 표시 전용이라 실행 요청에 싣지 않는다
        assertThat(preview).bodyJson().extractingPath("$.dataBody.notices.length()").isEqualTo(1);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.notices[0].code").isEqualTo("MANUAL_RESTOCK_CHECK");
        assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.paid.amount").isEqualTo(23_000);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.settledRefund.amount").isEqualTo(22_000);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.returnDeduction.amount").isEqualTo(1_000);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.expectedSettledRefund.amount").isEqualTo(22_000);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.refundCheck.matched").isEqualTo(true);

        MvcTestResult settled = settleOrder(requested.id(), seen, jsonString(preview, "$.dataBody.orderStatus.code"),
            jsonString(preview, "$.dataBody.action.code"), MemberRole.OWNER);

        assertThat(settled).hasStatus(200);
        assertThat(settled).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("COMPLETED");
        assertThat(settled).bodyJson().extractingPath("$.dataBody.recovery.situation.code").isEqualTo("NO_ACTION");
        assertThat(settled).bodyJson().extractingPath("$.dataBody.decisionHistory[0].kind").isEqualTo("ORDER_SETTLEMENT");
        assertThat(orderStatus(order.id())).isEqualTo("RETURNED");
        assertThat(jdbc.queryForMap("select from_status, changed_by_type, reason from orders.order_status_history where order_id = ? and to_status = 'RETURNED'",
            order.id())).containsEntry("from_status", "DELIVERED").containsEntry("changed_by_type", "ADMIN").containsEntry("reason", REASON);
        assertThat(claimRow(requested.id())).containsEntry("status", "COMPLETED").containsEntry("decision_reason", REASON);
        // 새 환불은 없다 — 결제 취소는 처음 반품 승인의 한 번뿐이다. 재고는 커밋 뒤 승인 기록(restock)대로 한 번 되돌린다
        verify(paymentCancelPort, times(1)).cancel(anyLong(), anyLong(), any());
        neverRecordsExternalRefund();
        verify(stockRestorationPort, times(1)).restoreReturn(eq(requested.id()), anyLong(), any());
        verify(stockRestorationPort, never()).restoreCancellation(anyLong(), anyLong(), any());
    }

    private static String jsonString(MvcTestResult result, String path) {
        try {
            return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8), path);
        } catch (java.io.UnsupportedEncodingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
