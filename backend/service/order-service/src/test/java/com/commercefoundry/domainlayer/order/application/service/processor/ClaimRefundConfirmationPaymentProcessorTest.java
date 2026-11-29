package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수동 환불 확정 전 payment 외부 확인 환불 기록의 결과 매핑 (#693) — 확정을 허락하는 RECORDED · ALREADY_REFUNDED 만 통과하고, UNCONFIRMED 409 ORDER_062(묶음별 문장) ·
 * UNAVAILABLE · 결과 없음 · 포트 예외 503 ORDER_063 다. 응답 경로가 정본이고 어긋나면 warn 이다. 테스트 값은 모두 가짜다.
 */
class ClaimRefundConfirmationPaymentProcessorTest {
    private static final Instant NOW = Instant.parse("2026-11-10T00:00:00Z");
    private static final Claim CLAIM = new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, krw(37_000), 77L, 0, null,
        "PAYMENT_017", List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER)), NOW, 4L);

    private final PaymentCancelPort port = mock(PaymentCancelPort.class);
    private final ClaimRefundConfirmationPaymentProcessor processor = new ClaimRefundConfirmationPaymentProcessor(port);
    private final Logger logger = (Logger) LoggerFactory.getLogger(ClaimRefundConfirmationPaymentProcessor.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(appender);
        appender.stop();
    }

    private void answers(PaymentExternalRefundQueryResult result) {
        when(port.recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(result);
    }

    private List<ILoggingEvent> warnings() {
        return appender.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
    }

    private static void assertCode(Runnable call, OrderErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("트랜잭션 밖에서만 부른다 — Propagation.NEVER (PG 잔액 조회를 기다리는 원격이다)")
    void runsOutsideTransactions() throws NoSuchMethodException {
        Transactional transactional = ClaimRefundConfirmationPaymentProcessor.class.getMethod("recordExternalRefund", Claim.class, ManualRefundChannel.class)
            .getAnnotation(Transactional.class);

        assertThat(transactional.propagation()).isEqualTo(Propagation.NEVER);
    }

    @ParameterizedTest
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("RECORDED · 같은 경로면 그 경로로 통과하고, 본문은 클레임에 저장된 결제 · 주문 · 클레임 아이디 · 환불액(통화 포함)이다 — warn 없음")
    void recordedWithSameChannelPasses(ManualRefundChannel channel) {
        answers(PaymentExternalRefundQueryResult.recorded(channel, "PG_VERIFIED"));

        assertThat(processor.recordExternalRefund(CLAIM, channel)).isEqualTo(ClaimRefundConfirmationInfo.recorded(channel));

        verify(port, times(1)).recordExternalRefund(77L, 1L, 2L, krw(37_000), channel);
        assertThat(warnings()).isEmpty();
    }

    @ParameterizedTest(name = "신고 {0}")
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("RECORDED 인데 원장 경로가 신고와 다르면(이미 기록된 클레임) 원장 경로로 통과하고 이중 환불 의심 warn 을 남긴다 — 결제 · 클레임 아이디 · 두 경로만, 금액 · 주문 없음")
    void recordedWithDifferentChannelUsesLedgerAndWarnsDoubleRefund(ManualRefundChannel reported) {
        ManualRefundChannel ledger = reported == ManualRefundChannel.PG ? ManualRefundChannel.OFF_PG : ManualRefundChannel.PG;
        answers(PaymentExternalRefundQueryResult.recorded(ledger, "CLAIM_ALREADY_RECORDED"));

        assertThat(processor.recordExternalRefund(CLAIM, reported)).isEqualTo(ClaimRefundConfirmationInfo.recorded(ledger));

        assertThat(warnings()).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("possible double refund", "ledger channel wins", "claimId=2", "paymentId=77",
                "requested=" + reported.name(), "recorded=" + ledger.name()).doesNotContain("37000").doesNotContain("orderId");
        });
    }

    @ParameterizedTest(name = "신고 {0}")
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("ALREADY_REFUNDED 는 경로 없이 통과하되 신고 경로와 무관하게 이중 환불 의심 warn 을 남긴다 — 우리 PG 취소가 이미 성공했는데 운영자가 또 환불했을 수 있다. 금액 · 주문 없음")
    void alreadyRefundedPassesWithoutChannelAndWarnsDoubleRefund(ManualRefundChannel reported) {
        answers(PaymentExternalRefundQueryResult.alreadyRefunded("CLAIM_REFUND_SUCCEEDED"));

        ClaimRefundConfirmationInfo result = processor.recordExternalRefund(CLAIM, reported);

        assertThat(result).isEqualTo(ClaimRefundConfirmationInfo.alreadyRefunded());
        assertThat(result.channel()).isNull();
        assertThat(warnings()).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("possible double refund", "PG cancel already succeeded", "claimId=2", "paymentId=77",
                "requested=" + reported.name()).doesNotContain("37000").doesNotContain("orderId");
        });
    }

    @ParameterizedTest
    @EnumSource(UnconfirmedReason.class)
    @DisplayName("UNCONFIRMED 는 409 ORDER_062 이고 메시지는 묶음별 운영자 문장이다 — 결제 쪽 사유 코드는 싣지 않는다")
    void unconfirmedIs062WithGroupGuidance(UnconfirmedReason group) {
        answers(PaymentExternalRefundQueryResult.unconfirmed(group, "SOME_PAYMENT_REASON"));

        assertThatThrownBy(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);
            assertThat(exception.getMessage()).startsWith("결제 기록에서 이 환불을 확인하지 못해").endsWith(ClaimRefundConfirmationPaymentProcessor.guidance(group))
                .doesNotContain("%s").doesNotContain("SOME_PAYMENT_REASON").doesNotContain(group.name());
        });
        assertThat(warnings()).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).contains("group=" + group.name()));
    }

    @Test
    @DisplayName("묶음 문장은 묶음마다 다르다 — 대기 중은 다시 시도를, 대조 불가는 시스템 관리자를 안내한다")
    void guidanceDiffersPerGroup() {
        assertThat(Arrays.stream(UnconfirmedReason.values()).map(ClaimRefundConfirmationPaymentProcessor::guidance).distinct()).hasSize(UnconfirmedReason.values().length);
        // 대기 문구에는 시간을 적지 않는다 — 남은 대기 시간은 결제 취소가 처음 만들어진 때(백오프) · lease 에 따라 건마다 다르다
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.WAITING)).contains("대기 기간", "끝난 뒤 다시 시도").doesNotContain("시간쯤")
            .doesNotContainPattern("\\d");
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.UNVERIFIABLE)).contains("가상계좌", "시스템 관리자");
    }

    @Test
    @DisplayName("UNAVAILABLE(시간 초과 · 서킷 · 결제사 조회 장애 등)은 503 ORDER_063 이고, 메시지는 결제 쪽에 기록됐을 수 있으니 같은 동작을 다시 하라고 안내한다")
    void unavailableIs063() {
        answers(PaymentExternalRefundQueryResult.unavailable("TRANSPORT_FAILURE"));

        assertThatThrownBy(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
            assertThat(exception.getMessage()).contains("기록됐을 수 있으니", "같은 동작을 다시").doesNotContain("TRANSPORT_FAILURE");
        });
    }

    @Test
    @DisplayName("Feign 이 아닌 포트 예외(서비스 토큰 발급 실패 등)도 503 ORDER_063 다 — 확정하지 않고 원인 메시지는 로그에 남기지 않는다")
    void portExceptionIs063() {
        when(port.recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any())).thenThrow(new IllegalStateException("token secret-ish detail"));

        assertCode(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG), OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        assertThat(warnings()).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).contains("IllegalStateException")
            .doesNotContain("secret-ish"));
    }

    @Test
    @DisplayName("결과가 없으면(null) 503 ORDER_063 다 — 확정을 허락하는 값으로 읽지 않는다")
    void nullResultIs063() {
        answers(null);

        assertCode(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG), OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
    }
}
