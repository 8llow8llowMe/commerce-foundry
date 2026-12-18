package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.global.properties.ClaimManualNoRefundProperties;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * '환불 없음' 수동 확정 전 payment 수동 무환불 봉인 (#795) — 플래그 게이트, 포트 인자 위치(결제 · 주문 · 클레임 아이디 · 환불액 · 관리자 · 출처 · 메모 원문),
 * outcome · 안내 묶음별 오류 코드와 문장, 메모가 로그 · 예외에 남지 않는지, 트랜잭션 밖에서만 도는지. 이 포트를 부르는 곳이 이 Processor 하나인지는
 * {@code OrderServiceArchitectureTest} 가 본다. 아이디 · 금액 · 메모는 모두 가짜다.
 */
class ClaimManualNoRefundProcessorTest {
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");
    private static final long ORDER_ID = 1L;
    private static final long CLAIM_ID = 50L;
    private static final long PAYMENT_ID = 77L;
    private static final long ACTOR_ID = 9L;
    private static final Money REFUND = krw(30_000);
    /** 앞뒤 공백 · 전각 공백을 일부러 넣는다 — 다듬지 않고 그대로 보내는지 본다. */
    private static final String MEMO = "  결제사 관리자 화면에서 환불 내역 없음 확인\u3000 ";

    private final PaymentCancelPort port = mock(PaymentCancelPort.class);
    private final ClaimManualNoRefundProcessor processor = new ClaimManualNoRefundProcessor(port, new ClaimManualNoRefundProperties(true));

    private final Logger processorLogger = (Logger) LoggerFactory.getLogger(ClaimManualNoRefundProcessor.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        logs.start();
        processorLogger.addAppender(logs);
    }

    @AfterEach
    void memoNeverLogged() {
        processorLogger.detachAppender(logs);
        logs.stop();
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).noneMatch(message -> message.contains("결제사 관리자 화면에서 환불 내역 없음"));
    }

    private static Claim rejectedRefund() {
        return new Claim(CLAIM_ID, ORDER_ID, Claim.cancellationRequestKey(ORDER_ID), Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, REFUND,
            PAYMENT_ID, 1, null, "PAYMENT_016", List.of(new ClaimItem(CLAIM_ID + 1, 101L, 1, ClaimItem.Reason.ORDER_MISTAKE)), NOW, 4L);
    }

    private void answers(PaymentManualNoRefundQueryResult result) {
        when(port.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, REFUND, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO)).thenReturn(result);
    }

    private OrderException refusal() {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() -> processor.confirm(rejectedRefund(), ACTOR_ID, ManualNoRefundSource.PG_CONSOLE,
            MEMO));
        assertThat(thrown).isInstanceOf(OrderException.class);
        OrderException refused = (OrderException) thrown;
        assertThat(refused.getMessage()).doesNotContain("결제사 관리자 화면에서 환불 내역 없음");
        assertThat(refused.getCause()).isNull();
        return refused;
    }

    @Test
    @DisplayName("확정(CONFIRMED)이면 그대로 돌아간다 — 포트 인자는 클레임의 결제 · 주문 · 클레임 아이디 · 환불액, JWT 관리자, 출처, 다듬지 않은 메모 원문 순이다")
    void confirmedPassesStoredValuesAndRawMemo() {
        answers(PaymentManualNoRefundQueryResult.confirmed("MANUAL_CONFIRMATION"));

        assertThatCode(() -> processor.confirm(rejectedRefund(), ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO)).doesNotThrowAnyException();

        ArgumentCaptor<Long> paymentId = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> orderId = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Long> claimId = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Money> amount = ArgumentCaptor.forClass(Money.class);
        ArgumentCaptor<Long> actorId = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<ManualNoRefundSource> source = ArgumentCaptor.forClass(ManualNoRefundSource.class);
        ArgumentCaptor<String> memo = ArgumentCaptor.forClass(String.class);
        verify(port).confirmNoRefundManually(paymentId.capture(), orderId.capture(), claimId.capture(), amount.capture(), actorId.capture(), source.capture(),
            memo.capture());
        assertThat(paymentId.getValue()).isEqualTo(PAYMENT_ID);
        assertThat(orderId.getValue()).isEqualTo(ORDER_ID);
        assertThat(claimId.getValue()).isEqualTo(CLAIM_ID);
        assertThat(amount.getValue()).isEqualTo(REFUND);
        assertThat(actorId.getValue()).isEqualTo(ACTOR_ID);
        assertThat(source.getValue()).isEqualTo(ManualNoRefundSource.PG_CONSOLE);
        assertThat(memo.getValue()).as("trim · 정규화 없이 같은 문자열").isEqualTo(MEMO).isSameAs(MEMO);
        verify(port, never()).confirmNoRefund(anyLong(), anyLong(), anyLong(), any());
        verify(port, never()).cancel(anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("플래그가 꺼져 있으면 requireEnabled · confirm 모두 503 ORDER_081 이고 payment 를 부르지 않는다")
    void disabledNeverCallsPayment() {
        ClaimManualNoRefundProcessor disabled = new ClaimManualNoRefundProcessor(port, new ClaimManualNoRefundProperties(false));

        assertThatThrownBy(disabled::requireEnabled).isInstanceOfSatisfying(OrderException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_DISABLED));
        assertThatThrownBy(() -> disabled.confirm(rejectedRefund(), ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO))
            .isInstanceOfSatisfying(OrderException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_DISABLED));
        verifyNoInteractions(port);
        assertThatCode(processor::requireEnabled).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("이미 환불(REFUNDED)이면 일반 취소 거절과 같은 409 ORDER_052 다")
    void refundedIs052() {
        answers(PaymentManualNoRefundQueryResult.refunded("CLAIM_REFUND_SUCCEEDED"));

        assertThat(refusal().getErrorCode()).isEqualTo(OrderErrorCode.CANCELLATION_REJECTION_REFUND_FOUND);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(UnconfirmedReason.class)
    @DisplayName("미확정(UNCONFIRMED)은 묶음과 무관하게 409 ORDER_079 이고, 메시지는 묶음별 운영자 문장이다 — 결제 쪽 사유 코드는 싣지 않는다")
    void unconfirmedIs079WithGroupGuidance(UnconfirmedReason group) {
        answers(PaymentManualNoRefundQueryResult.unconfirmed(group, "SOME_REASON"));

        OrderException refused = refusal();

        assertThat(refused.getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_UNVERIFIED);
        assertThat(refused.getMessage()).startsWith("'환불 없음'으로 확정하지 못해 취소를 거절하지 않았습니다. ")
            .endsWith(ClaimManualNoRefundProcessor.guidance(group, null)).doesNotContain("SOME_REASON").doesNotContain("봉인");
    }

    @Test
    @DisplayName("묶음별 문장 — 환불 진행 중은 잠시 뒤 같은 메모로, 결제사 조회 가능은 일반 취소 거절, 결제 쪽 기록과 다름은 처음 대표 · 같은 메모 뒤 개발자 확인, 나머지는 개발자 확인이다")
    void guidancePerGroup() {
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.REFUND_IN_PROGRESS, null)).contains("진행 중", "잠시 뒤", "같은 메모");
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.PG_VERIFIABLE, null)).contains("일반 '결제 후 취소 거절'");
        // 근거 충돌로 단정하지 않는다 — PAYMENT_019 는 주문 · 금액 불일치에서도 난다
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.EVIDENCE_CONFLICT, null))
            .contains("결제 쪽 기록이 이 요청과 다릅니다", "처음 확정한 대표가 같은 메모로", "시스템 관리자").doesNotContain("근거 충돌");
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.REQUEST_REJECTED, null)).contains("시스템 관리자");
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, null)).contains("시스템 관리자");
        for (UnconfirmedReason group : UnconfirmedReason.values()) {
            assertThat(ClaimManualNoRefundProcessor.guidance(group, null)).as("기술 코드 없음").doesNotContainPattern("[A-Z_]{3,}");
        }
    }

    @Test
    @DisplayName("미확정이어도 결제 쪽 클레임 행이 환불을 거부하면(paymentSealed=true — 결제사 거절 또는 봉인) 재요청을 막는 기록이 있다는 문장을 덧붙인다 — "
        + "'환불 없음' 봉인으로 단정하지 않고, false · null 이면 붙이지 않는다")
    void sealedUnconfirmedAppendsRefundRefusingRecord() {
        answers(PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, "RETAINED_SHORT", true));

        assertThat(refusal().getMessage()).endsWith("시스템 관리자에게 확인을 요청해 주세요. 결제 쪽에 이 취소의 환불 재요청을 막는 기록(결제사 거절 또는 봉인)이 있습니다.");
        // payment 의 sealed 는 REJECTED(결제사 거절) · VOIDED(봉인) 둘 다라 '환불 없음' 봉인 · 환불 경로 닫힘으로 단정하지 않는다 — "환불 진행 중" 문구와도 어긋나지 않는다
        for (UnconfirmedReason group : UnconfirmedReason.values()) {
            assertThat(ClaimManualNoRefundProcessor.guidance(group, true)).as(group.name())
                .doesNotContain("'환불 없음'으로 봉인", "닫혔", "근거 충돌").doesNotContainPattern("[A-Z_]{3,}");
        }
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.REFUND_IN_PROGRESS, false)).doesNotContain("봉인");
        assertThat(ClaimManualNoRefundProcessor.guidance(UnconfirmedReason.REFUND_IN_PROGRESS, null)).doesNotContain("봉인");
    }

    @Test
    @DisplayName("결과를 받지 못함(UNAVAILABLE) · 결과 없음 · Feign 밖 예외는 503 ORDER_080 이다 — 결제 쪽에는 봉인됐을 수 있어 메모를 바꾸지 말라고 안내한다")
    void unavailableIs080() {
        answers(PaymentManualNoRefundQueryResult.unavailable("TRANSPORT_FAILURE"));
        OrderException unavailable = refusal();
        assertThat(unavailable.getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        assertThat(unavailable.getMessage()).contains("메모를 바꾸지 말고");

        doReturn(null).when(port).confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, REFUND, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO);
        assertThat(refusal().getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);

        when(port.confirmNoRefundManually(PAYMENT_ID, ORDER_ID, CLAIM_ID, REFUND, ACTOR_ID, ManualNoRefundSource.PG_CONSOLE, MEMO))
            .thenThrow(new IllegalStateException("token issuer down " + MEMO));
        assertThat(refusal().getErrorCode()).isEqualTo(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.contains("error=IllegalStateException"))
            .noneMatch(message -> message.contains("token issuer down"));
    }

    @Test
    @DisplayName("트랜잭션 밖에서만 부른다(Propagation.NEVER) — 원격을 기다리는 동안 DB 커넥션 · 주문 잠금을 쥐지 않는다")
    void runsOutsideTransactions() throws NoSuchMethodException {
        Transactional transactional = ClaimManualNoRefundProcessor.class
            .getMethod("confirm", Claim.class, long.class, ManualNoRefundSource.class, String.class).getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.propagation()).isEqualTo(Propagation.NEVER);
    }
}
