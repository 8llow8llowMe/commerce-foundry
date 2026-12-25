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
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.global.properties.ClaimUnreconciledRefundProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    /** 원문이 로그 · 예외에 남지 않는지 보려고 다른 곳에 나오지 않는 값을 쓴다. */
    private static final UnreconciledRefundEvidence EVIDENCE = new UnreconciledRefundEvidence(9_001, "합성 사유 원문", LocalDate.of(2026, 1, 15), "SYNTH-TRANSFER-01");

    private final PaymentCancelPort port = mock(PaymentCancelPort.class);
    private final ClaimRefundConfirmationPaymentProcessor processor = processor(false);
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

    private ClaimRefundConfirmationPaymentProcessor processor(boolean unreconciledRefundEnabled) {
        return new ClaimRefundConfirmationPaymentProcessor(port, new ClaimUnreconciledRefundProperties(unreconciledRefundEnabled));
    }

    private void answers(PaymentExternalRefundQueryResult result) {
        when(port.recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any())).thenReturn(result);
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
        Transactional transactional = ClaimRefundConfirmationPaymentProcessor.class
            .getMethod("recordExternalRefund", Claim.class, ManualRefundChannel.class, UnreconciledRefundEvidence.class).getAnnotation(Transactional.class);

        assertThat(transactional.propagation()).isEqualTo(Propagation.NEVER);
    }

    @ParameterizedTest
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("RECORDED · 같은 경로면 그 경로로 통과하고, 본문은 클레임에 저장된 결제 · 주문 · 클레임 아이디 · 환불액(통화 포함)이다 — warn 없음")
    void recordedWithSameChannelPasses(ManualRefundChannel channel) {
        answers(PaymentExternalRefundQueryResult.recorded(channel, true, "PG_VERIFIED"));

        assertThat(processor.recordExternalRefund(CLAIM, channel, null)).isEqualTo(ClaimRefundConfirmationInfo.recorded(channel, true));

        verify(port, times(1)).recordExternalRefund(77L, 1L, 2L, krw(37_000), channel, null);
        assertThat(warnings()).isEmpty();
    }

    @ParameterizedTest(name = "신고 {0}")
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("RECORDED 인데 원장 경로가 신고와 다르면(이미 기록된 클레임) 원장 경로로 통과하고 이중 환불 의심 warn 을 남긴다 — 결제 · 클레임 아이디 · 두 경로만, 금액 · 주문 없음")
    void recordedWithDifferentChannelUsesLedgerAndWarnsDoubleRefund(ManualRefundChannel reported) {
        ManualRefundChannel ledger = reported == ManualRefundChannel.PG ? ManualRefundChannel.OFF_PG : ManualRefundChannel.PG;
        answers(PaymentExternalRefundQueryResult.recorded(ledger, true, "CLAIM_ALREADY_RECORDED"));

        assertThat(processor.recordExternalRefund(CLAIM, reported, null)).isEqualTo(ClaimRefundConfirmationInfo.recorded(ledger, true));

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

        ClaimRefundConfirmationInfo result = processor.recordExternalRefund(CLAIM, reported, null);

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

        assertThatThrownBy(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG, null)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);
            assertThat(exception.getMessage()).startsWith("결제 기록에서 이 환불을 확인하지 못해").endsWith(ClaimRefundConfirmationPaymentProcessor.guidance(group, false))
                .doesNotContain("%s").doesNotContain("SOME_PAYMENT_REASON").doesNotContain(group.name());
        });
        assertThat(warnings()).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).contains("group=" + group.name()));
    }

    @Test
    @DisplayName("묶음 문장은 묶음마다 다르다 — 대기 중은 다시 시도를, 대조 불가는 시스템 관리자를 안내한다")
    void guidanceDiffersPerGroup() {
        for (boolean evidenceAcceptable : new boolean[] {false, true}) {
            assertThat(Arrays.stream(UnconfirmedReason.values()).map(reason -> ClaimRefundConfirmationPaymentProcessor.guidance(reason, evidenceAcceptable)).distinct())
                .hasSize(UnconfirmedReason.values().length);
        }
        // 대기 문구에는 시간을 적지 않는다 — 남은 대기 시간은 결제 취소가 처음 만들어진 때(백오프) · lease 에 따라 건마다 다르다
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.WAITING, false)).contains("대기 기간", "끝난 뒤 다시 시도").doesNotContain("시간쯤")
            .doesNotContainPattern("\\d");
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.UNVERIFIABLE, false)).contains("가상계좌", "시스템 관리자");
        // 대조 불가 결제가 봉인됐으면 안내한 방법으로도 끝나지 않는다 — 막다른 길에 두지 않는다
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.SEALED, false)).contains("그 방법으로 다시 시도")
            .endsWith("계속 막히면 시스템 관리자에게 문의해 주세요.");
    }

    @Test
    @DisplayName("UNAVAILABLE(시간 초과 · 서킷 · 결제사 조회 장애 등)은 503 ORDER_063 이고, 메시지는 결제 쪽에 기록됐을 수 있으니 같은 동작을 다시 하라고 안내한다")
    void unavailableIs063() {
        answers(PaymentExternalRefundQueryResult.unavailable("TRANSPORT_FAILURE"));

        assertThatThrownBy(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG, null)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
            assertThat(exception.getMessage()).contains("기록됐을 수 있으니", "같은 동작을 다시").doesNotContain("TRANSPORT_FAILURE");
        });
    }

    @Test
    @DisplayName("Feign 이 아닌 포트 예외(서비스 토큰 발급 실패 등)도 503 ORDER_063 다 — 확정하지 않고 원인 메시지는 로그에 남기지 않는다")
    void portExceptionIs063() {
        when(port.recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any())).thenThrow(new IllegalStateException("token secret-ish detail"));

        assertCode(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, null), OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        assertThat(warnings()).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).contains("IllegalStateException")
            .doesNotContain("secret-ish"));
    }

    @Test
    @DisplayName("결과가 없으면(null) 503 ORDER_063 다 — 확정을 허락하는 값으로 읽지 않는다")
    void nullResultIs063() {
        answers(null);

        assertCode(() -> processor.recordExternalRefund(CLAIM, ManualRefundChannel.PG, null), OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
    }

    // ---- 대조 불가 결제의 근거 (#879) ----

    @ParameterizedTest(name = "플래그 {0} · {1} · 근거 {2} → 싣는다 {3}")
    @CsvSource({
        "true, OFF_PG, true, true",
        "true, OFF_PG, false, false",
        "true, PG, true, false",
        "true, PG, false, false",
        "false, OFF_PG, true, false",
        "false, OFF_PG, false, false",
        "false, PG, true, false",
        "false, PG, false, false"
    })
    @DisplayName("근거는 플래그 ON · OFF_PG · 근거 있음일 때만 payment 에 싣는다 — 나머지는 근거 없이 지금과 같은 호출이다")
    void evidenceIsSentOnlyWhenEnabledAndOffPgAndPresent(boolean enabled, ManualRefundChannel channel, boolean given, boolean sent) {
        answers(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED"));

        assertCode(() -> processor(enabled).recordExternalRefund(CLAIM, channel, given ? EVIDENCE : null), OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);

        verify(port, times(1)).recordExternalRefund(77L, 1L, 2L, krw(37_000), channel, sent ? EVIDENCE : null);
        assertThat(warnings()).singleElement().satisfies(event -> assertThat(event.getFormattedMessage()).contains("evidence=" + (sent ? "present" : "absent")));
    }

    @ParameterizedTest(name = "플래그 {0} · {1} · 근거 {2} → 근거 입력 안내 {3}")
    @CsvSource({
        "true, OFF_PG, false, true",
        "true, PG, false, true",
        "true, PG, true, true",
        "true, OFF_PG, true, false",
        "false, OFF_PG, false, false",
        "false, OFF_PG, true, false",
        "false, PG, false, false"
    })
    @DisplayName("대조 불가 안내는 플래그가 켜져 있고 근거를 싣지 않았을 때만 무엇을 입력할지 알려 준다 — 꺼져 있거나 이미 실었으면 지금과 같은 문장이다")
    void unverifiableGuidanceTellsWhatToEnter(boolean enabled, ManualRefundChannel channel, boolean given, boolean tellsEvidence) {
        answers(PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.UNVERIFIABLE, "PG_CHECK_UNSUPPORTED"));

        assertThatThrownBy(() -> processor(enabled).recordExternalRefund(CLAIM, channel, given ? EVIDENCE : null))
            .isInstanceOfSatisfying(OrderException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);
                if (tellsEvidence) {
                    assertThat(exception.getMessage()).contains("'" + ManualRefundChannel.OFF_PG.getDisplayName() + "'", "환불일", "이체 확인번호", "다시 시도")
                        .containsSubsequence("이 취소가 처리되지 않았는지 먼저 확인", "이미 환불돼 있으면 시스템 관리자에게 문의", "함께 입력", "계좌번호 · 고객 정보는 입력하지 마세요");
                } else {
                    assertThat(exception.getMessage()).endsWith("이 결제는 결제사 잔액으로 환불을 확인할 수 없는 결제(가상계좌 · 해외 통화 등)라 지금은 환불 완료로 확정할 수 없습니다. "
                        + "시스템 관리자에게 문의해 주세요.");
                }
            });
    }

    @Test
    @DisplayName("근거로 남긴 기록은 대조 없음(pgReconciled=false)으로 통과하고, 이전 payment 의 모름(null)은 그대로 둔다")
    void unreconciledRecordPassesWithFlag() {
        answers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, false, "UNRECONCILED_EVIDENCE"));
        assertThat(processor(true).recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE))
            .isEqualTo(ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, false));

        answers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, null, "PG_VERIFIED"));
        assertThat(processor(true).recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE).pgReconciled()).isNull();
        assertThat(warnings()).isEmpty();
    }

    @Test
    @DisplayName("근거 불일치는 이중 환불 확인을 먼저, 그다음 처음 값 또는 빈 값으로 다시 하라고 안내하고, 환불일 범위 밖은 날짜를 고치라고 안내한다")
    void evidenceGuidance() {
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.EVIDENCE_CONFLICT, false))
            .startsWith("이번에 따로 송금했다면 이중 환불인지 먼저 확인해 주세요.").containsSubsequence("송금이 한 번뿐이었다면", "처음 입력한 값", "모두 비우고");
        assertThat(ClaimRefundConfirmationPaymentProcessor.guidance(UnconfirmedReason.EVIDENCE_DATE_INVALID, false)).contains("환불일", "결제 승인일", "다시 입력");
    }

    @Test
    @DisplayName("근거 불일치는 두 번째 송금의 신호라 거절하면서 이중 환불 의심 warn 을 남긴다 — 다른 거절에는 남기지 않고, 근거 값은 싣지 않는다")
    void evidenceConflictWarnsDoubleRefund() {
        for (UnconfirmedReason group : UnconfirmedReason.values()) {
            appender.list.clear();
            answers(PaymentExternalRefundQueryResult.unconfirmed(group, "SOME_PAYMENT_REASON"));
            assertCode(() -> processor(true).recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE), OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);

            String message = warnings().getFirst().getFormattedMessage();
            assertThat(warnings()).hasSize(1);
            assertThat(message.contains("refund confirmation possible double refund")).as(group.name()).isEqualTo(group == UnconfirmedReason.EVIDENCE_CONFLICT);
            assertThat(message).contains("claimId=2", "paymentId=77", "requested=OFF_PG", "group=" + group.name(), "reason=SOME_PAYMENT_REASON", "evidence=present")
                .doesNotContain(EVIDENCE.reason(), EVIDENCE.transferReference(), EVIDENCE.refundedOn().toString());
        }
    }

    @Test
    @DisplayName("사유 · 환불일 · 이체 확인번호 · 관리자 아이디는 어느 결과에서도 로그 · 예외 · toString 에 남지 않는다")
    void evidenceIsNeverLeaked() {
        String[] secrets = {EVIDENCE.reason(), EVIDENCE.transferReference(), EVIDENCE.refundedOn().toString(), Long.toString(EVIDENCE.actorId())};
        ClaimRefundConfirmationPaymentProcessor enabled = processor(true);
        List<PaymentExternalRefundQueryResult> refused = Stream.concat(
            Arrays.stream(UnconfirmedReason.values()).map(group -> PaymentExternalRefundQueryResult.unconfirmed(group, "SOME_PAYMENT_REASON")),
            Stream.of(PaymentExternalRefundQueryResult.unavailable("TRANSPORT_FAILURE"))).toList();
        for (PaymentExternalRefundQueryResult result : refused) {
            answers(result);
            assertThatThrownBy(() -> enabled.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE)).isInstanceOf(OrderException.class)
                .satisfies(exception -> assertThat(exception.toString()).doesNotContain(secrets)).hasNoCause();
        }
        answers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.OFF_PG, false, "UNRECONCILED_EVIDENCE"));
        enabled.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE);
        answers(PaymentExternalRefundQueryResult.recorded(ManualRefundChannel.PG, true, "CLAIM_ALREADY_RECORDED"));
        enabled.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE);
        when(port.recordExternalRefund(anyLong(), anyLong(), anyLong(), any(), any(), any())).thenThrow(new IllegalStateException(EVIDENCE.reason()));
        assertThatThrownBy(() -> enabled.recordExternalRefund(CLAIM, ManualRefundChannel.OFF_PG, EVIDENCE)).hasNoCause()
            .satisfies(exception -> assertThat(exception.toString()).doesNotContain(secrets));

        assertThat(appender.list).hasSizeGreaterThan(refused.size()).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(secrets));
        assertThat(EVIDENCE.toString()).doesNotContain(secrets);
    }
}
