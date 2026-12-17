package com.commercefoundry.domainlayer.order.domain.model;

import static com.commercefoundry.domainlayer.order.domain.model.ReturnRefundPolicy.Fault.CUSTOMER;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClaimTest {

    private static final Instant NOW = Instant.parse("2026-11-06T00:00:00.123456789Z");
    private static final Claim.Decision REJECTION = new Claim.Decision("검수 불합격", 9, NOW, null);
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration LEASE = Duration.ofMinutes(2);

    private static Order paidOrder() {
        AtomicLong ids = new AtomicLong(10);
        Order placed = Order.place(1L, 7L, domesticQuote(quoteLine(9001, 10_000, 2), quoteLine(9002, 5_000, 1)), ids::incrementAndGet, address("KR"), 99L,
            NOW);
        return new Order(placed.id(), placed.memberId(), OrderStatus.PAID, placed.quote(), placed.itemIds(), placed.shippingAddress(),
            placed.stockReservationId(), placed.paymentDueAt(), null, null, Instant.EPOCH, 2L);
    }

    private static Claim requested() {
        AtomicLong ids = new AtomicLong(500);
        Order order = paidOrder();
        return stored(Claim.requestCancellation(400L, order, 77L, CancellationRefundPolicy.fullRefund(order), OrderCancelReason.ORDER_MISTAKE,
            ids::incrementAndGet, NOW, LEASE));
    }

    private static Claim stored(Claim claim) {
        return new Claim(claim.id(), claim.orderId(), claim.requestKey(), claim.type(), claim.status(), claim.expectedRefund(), claim.paymentId(),
            claim.attemptCount(), claim.nextAttemptAt(), claim.failureCode(), claim.items(), NOW, 0L);
    }

    @Test
    @DisplayName("전체 취소 클레임은 주문 전 항목 · 전 수량, 결정적 키, 사유 이름 매핑, 환불액 · 결제 아이디, 접수 시각(마이크로초)을 싣는다")
    void requestCancellation() {
        Order order = paidOrder();
        AtomicLong ids = new AtomicLong(500);

        Claim claim = Claim.requestCancellation(400L, order, 77L, krw(28_000), OrderCancelReason.PAYMENT_ISSUE, ids::incrementAndGet, NOW, LEASE);

        assertThat(claim.type()).isEqualTo(Claim.Type.CANCELLATION);
        assertThat(claim.status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(claim.requestKey()).isEqualTo(Claim.cancellationRequestKey(order.id())).isEqualTo(Claim.cancellationRequestKey(1L));
        assertThat(claim.requestKey()).isNotEqualTo(Claim.cancellationRequestKey(2L));
        assertThat(claim.requestKey()).isEqualTo(UUID.nameUUIDFromBytes("cancellation:1".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(claim.items()).extracting(ClaimItem::orderItemId, ClaimItem::quantity, ClaimItem::reason).containsExactly(
            org.assertj.core.groups.Tuple.tuple(order.itemIds().get(0), 2, ClaimItem.Reason.PAYMENT_ISSUE),
            org.assertj.core.groups.Tuple.tuple(order.itemIds().get(1), 1, ClaimItem.Reason.PAYMENT_ISSUE));
        assertThat(claim.expectedRefund()).isEqualTo(krw(28_000));
        assertThat(claim.paymentId()).isEqualTo(77L);
        assertThat(claim.attemptCount()).isZero();
        assertThat(claim.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(claim.failureCode()).isNull();
        assertThat(claim.isNew()).isTrue();
    }

    @Test
    @DisplayName("취소 사유는 모두 클레임 사유로 이름 그대로 옮겨지고, 반품 접수 사유는 반품 3종만이다")
    void reasonMapping() {
        for (OrderCancelReason reason : OrderCancelReason.values()) {
            assertThat(ClaimItem.Reason.of(reason).name()).isEqualTo(reason.name());
        }
        assertThat(List.of(ClaimItem.Reason.values())).filteredOn(ClaimItem.Reason::isReturnReason)
            .containsExactly(ClaimItem.Reason.CHANGE_OF_MIND, ClaimItem.Reason.DEFECTIVE, ClaimItem.Reason.WRONG_ITEM);
    }

    @Test
    @DisplayName("취소 클레임은 결제 아이디 · 0보다 큰 주문 통화 환불액(총액 이하)이 있어야 하고, 반품은 결제 아이디를 두지 않는다")
    void cancellationInvariants() {
        Order order = paidOrder();
        AtomicLong ids = new AtomicLong(500);
        List<ClaimItem> items = List.of(new ClaimItem(1, 11, 1, ClaimItem.Reason.OTHER));

        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, 77L, krw(28_001), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, LEASE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, 77L, Money.of(100, CurrencyCode.USD), OrderCancelReason.OTHER, ids::incrementAndGet,
            NOW, LEASE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, 77L, krw(0), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, LEASE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, 0L, krw(100), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, LEASE))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(1, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, null, 77L, 0, null, null, items, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(1, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, 77L, 0, null, null, items, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(1, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(1), 77L, -1, null, null, items, null,
            null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(1, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, krw(1), 77L, 0, null, "X".repeat(41),
            items, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("성공 경로 — REQUESTED → REFUNDED(횟수 0, 다음 시각) → COMPLETED(다음 시각 없음). 같은 전이를 다시 하면 그대로다")
    void successLifecycle() {
        Claim requested = requested().retryLater(NOW, MINUTE, HOUR);

        Claim refunded = requested.markRefunded(NOW);
        Claim completed = refunded.complete();

        assertThat(refunded.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(refunded.attemptCount()).as("복원 단계는 0 부터 센다").isZero();
        assertThat(refunded.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:00:00.123456Z"));
        assertThat(refunded.markRefunded(NOW.plusSeconds(60))).isSameAs(refunded);
        assertThat(completed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(completed.nextAttemptAt()).isNull();
        assertThat(completed.complete()).isSameAs(completed);
        assertThat(completed).usingRecursiveComparison().comparingOnlyFields("id", "orderId", "requestKey", "expectedRefund", "paymentId", "items", "version")
            .isEqualTo(requested);
    }

    @Test
    @DisplayName("종결 실패 — REQUESTED 만 REFUND_FAILED, REFUNDED 만 RESTORATION_FAILED 이고 실패 코드를 남기며 다음 시각을 지운다")
    void failures() {
        Claim requested = requested();
        Claim refunded = requested.markRefunded(NOW);

        Claim refundFailed = requested.failRefund("PAYMENT_016");
        Claim restorationFailed = refunded.failRestoration("PRODUCT_028");

        assertThat(refundFailed.status()).isEqualTo(Claim.Status.REFUND_FAILED);
        assertThat(refundFailed.failureCode()).isEqualTo("PAYMENT_016");
        assertThat(refundFailed.nextAttemptAt()).isNull();
        assertThat(restorationFailed.status()).isEqualTo(Claim.Status.RESTORATION_FAILED);
        assertThat(restorationFailed.failureCode()).isEqualTo("PRODUCT_028");
        assertThat(restorationFailed.nextAttemptAt()).isNull();
        assertThatThrownBy(() -> refunded.failRefund("PAYMENT_016")).as("환불 확정 뒤에는 환불 실패로 못 간다").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested.failRestoration("PRODUCT_028")).as("환불 전에는 복원 실패가 없다").isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = {"REFUND_FAILED", "RESTORATION_FAILED", "COMPLETED"})
    @DisplayName("종결 상태에서는 환불 확정 · 재시도 · 실패 전이를 하지 않는다(완료의 완료는 그대로)")
    void terminalStatusesRejectTransitions(Claim.Status terminal) {
        Claim base = requested();
        Claim claim = new Claim(base.id(), base.orderId(), base.requestKey(), base.type(), terminal, base.expectedRefund(), base.paymentId(), 3, null,
            terminal == Claim.Status.COMPLETED ? null : "PAYMENT_016", base.items(), NOW, 4L);

        assertThatThrownBy(() -> claim.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> claim.retryLater(NOW, MINUTE, HOUR)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> claim.failRefund("X_001")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> claim.failRestoration("X_001")).isInstanceOf(IllegalStateException.class);
        if (terminal != Claim.Status.COMPLETED) {
            assertThatThrownBy(claim::complete).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("미확정 재시도는 상태를 두고 횟수 +1, 간격은 1분부터 두 배 · 상한 1시간이다(큰 횟수도 넘치지 않는다)")
    void retryBackoff() {
        Claim claim = requested();
        List<Long> minutes = new java.util.ArrayList<>();
        for (int attempt = 0; attempt < 8; attempt++) {
            claim = claim.retryLater(NOW, MINUTE, HOUR);
            minutes.add(Duration.between(Instant.parse("2026-11-06T00:00:00.123456Z"), claim.nextAttemptAt()).toMinutes());
        }

        assertThat(claim.status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(claim.attemptCount()).isEqualTo(8);
        assertThat(minutes).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L);
        Claim many = new Claim(claim.id(), claim.orderId(), claim.requestKey(), claim.type(), Claim.Status.REFUNDED, claim.expectedRefund(), claim.paymentId(),
            200, NOW, null, claim.items(), NOW, 9L);
        assertThat(many.retryLater(NOW, MINUTE, HOUR).nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T01:00:00.123456Z"));
        Claim finalClaim = claim;
        assertThatThrownBy(() -> finalClaim.retryLater(NOW, Duration.ZERO, HOUR)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> finalClaim.retryLater(NOW, HOUR, MINUTE)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("저장 전 클레임 · 반품 클레임은 취소 수명 전이를 하지 않는다")
    void onlyStoredCancellationClaimsTransition() {
        Order order = paidOrder();
        AtomicLong ids = new AtomicLong(500);
        Claim unsaved = Claim.requestCancellation(400L, order, 77L, krw(100), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, LEASE);
        Claim returnClaim = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);

        assertThatThrownBy(() -> unsaved.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> unsaved.retryLater(NOW, MINUTE, HOUR)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> returnClaim.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> returnClaim.retryLater(NOW, MINUTE, HOUR)).isInstanceOf(IllegalStateException.class);
        assertThat(returnClaim.paymentId()).isNull();
        assertThat(returnClaim.attemptCount()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = "APPROVED", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("취소 클레임의 다음 시도 시각은 대기 상태(REQUESTED · REFUNDED)에만, 실패 코드는 종결 실패에만 있다 — DB check 와 같다")
    void cancellationAttemptColumnsFollowStatus(Claim.Status status) {
        List<ClaimItem> items = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));
        Instant next = Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null;
        String code = status.isFailed() ? "PAYMENT_016" : null;

        assertThat(cancellation(status, next, code, items).status()).isEqualTo(status);
        assertThatThrownBy(() -> cancellation(status, next == null ? NOW : null, code, items)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cancellation(status, next, code == null ? "PAYMENT_016" : null, items)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("항목 사유는 유형과 짝이 맞아야 한다 — 반품은 반품 사유 3종, 취소는 취소 사유(OrderCancelReason 과 같은 이름)만")
    void itemReasonsMatchType() {
        for (ClaimItem.Reason reason : ClaimItem.Reason.values()) {
            List<ClaimItem> items = List.of(new ClaimItem(3, 11, 1, reason));
            if (reason.isReturnReason()) {
                new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, items, NOW, 0L);
            } else {
                assertThatThrownBy(() -> new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, items, NOW, 0L))
                    .as(reason.name()).isInstanceOf(IllegalArgumentException.class);
            }
            if (reason.isCancellationReason()) {
                cancellation(Claim.Status.REQUESTED, NOW, null, items);
            } else {
                assertThatThrownBy(() -> cancellation(Claim.Status.REQUESTED, NOW, null, items)).as(reason.name()).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(List.of(ClaimItem.Reason.values())).filteredOn(ClaimItem.Reason::isCancellationReason)
            .containsExactly(ClaimItem.Reason.CHANGE_OF_MIND, ClaimItem.Reason.ORDER_MISTAKE, ClaimItem.Reason.PAYMENT_ISSUE, ClaimItem.Reason.OTHER);
    }

    @Test
    @DisplayName("접수의 다음 시도 시각은 now + lease 이고, lease 는 양수여야 한다")
    void leaseDefersFirstScheduledAttempt() {
        Order order = paidOrder();
        AtomicLong ids = new AtomicLong(500);

        assertThat(Claim.requestCancellation(400L, order, 77L, krw(100), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, Duration.ofSeconds(30))
            .nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:00:30.123456Z"));
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, 77L, krw(100), OrderCancelReason.OTHER, ids::incrementAndGet, NOW, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("미확정으로 닫힌 환불 실패(REFUND_UNCONFIRMED)만 늦게 온 환불 성공을 받아 REFUNDED 로 간다 — 종결 거절 코드는 그대로 거절한다")
    void lateRefundSuccessOnlyForUnconfirmed() {
        Claim base = requested();
        Claim unconfirmed = base.retryLater(NOW, MINUTE, HOUR).failRefund(Claim.REFUND_UNCONFIRMED);
        Claim rejected = base.failRefund("PAYMENT_016");

        Claim refunded = unconfirmed.markRefunded(NOW.plus(LEASE));

        assertThat(refunded.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(refunded.failureCode()).isNull();
        assertThat(refunded.attemptCount()).as("복원 단계 횟수는 0 부터").isZero();
        assertThat(refunded.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThatThrownBy(() -> rejected.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        Claim restorationUnconfirmed = base.markRefunded(NOW).failRestoration(Claim.RESTORATION_UNCONFIRMED);
        assertThatThrownBy(() -> restorationUnconfirmed.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThat(Claim.REFUND_UNCONFIRMED.length()).isLessThanOrEqualTo(Claim.FAILURE_CODE_MAX_LENGTH);
        assertThat(Claim.RESTORATION_UNCONFIRMED.length()).isLessThanOrEqualTo(Claim.FAILURE_CODE_MAX_LENGTH);
    }

    @Test
    @DisplayName("선점은 대기 상태(REQUESTED · REFUNDED)의 다음 시각만 미루고 상태 · 횟수는 두며, 종결 · 저장 전 클레임은 선점하지 않는다")
    void holdUntilDefersOnlyAwaitingClaims() {
        Claim requested = requested().retryLater(NOW, MINUTE, HOUR);
        Instant until = NOW.plus(LEASE);

        Claim held = requested.holdUntil(until);
        Claim heldRefunded = requested.markRefunded(NOW).holdUntil(until);

        assertThat(held.status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(held.attemptCount()).isEqualTo(1);
        assertThat(held.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(heldRefunded.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThatThrownBy(() -> requested.failRefund("PAYMENT_016").holdUntil(until)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested.markRefunded(NOW).complete().holdUntil(until)).isInstanceOf(IllegalStateException.class);
        Order order = paidOrder();
        Claim unsaved = Claim.requestCancellation(400L, order, 77L, krw(100), OrderCancelReason.OTHER, new AtomicLong(500)::incrementAndGet, NOW, LEASE);
        assertThatThrownBy(() -> unsaved.holdUntil(until)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void confirmedSuccessOverridesFailureWithoutChangingOrdinaryContract() {
        Claim base = requested();
        for (String code : List.of("PAYMENT_016", "PAYMENT_019", Claim.REFUND_UNCONFIRMED)) {
            Claim failed = base.failRefund(code);
            assertThat(base.hasSameRefundRequest(failed)).isTrue();
            assertThat(failed.markConfirmedRefund(NOW).status()).isEqualTo(Claim.Status.REFUNDED);
        }
        assertThat(base.hasSameRefundRequest(null)).isFalse();
        assertThat(base.markConfirmedRefund(NOW).hasRecordedRefund()).isTrue();
        assertThatThrownBy(() -> base.markRefunded(NOW).markConfirmedRefund(NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refundFingerprintIncludesAllImmutableRequestFields() {
        Claim source = requested();
        for (int field = 0; field < 7; field++) {
            Claim.Type type = field == 3 ? Claim.Type.RETURN : source.type();
            Money amount = field == 5 ? krw(source.expectedRefund().amount() + 1)
                : field == 6 ? Money.of(source.expectedRefund().amount(), CurrencyCode.USD) : source.expectedRefund();
            List<ClaimItem> items = field == 3 ? source.items().stream()
                .map(item -> new ClaimItem(item.id(), item.orderItemId(), item.quantity(), ClaimItem.Reason.DEFECTIVE)).toList() : source.items();
            Claim changed = new Claim(field == 0 ? source.id() + 1 : source.id(), field == 1 ? source.orderId() + 1 : source.orderId(),
                field == 2 ? UUID.randomUUID() : source.requestKey(), type, source.status(), amount,
                field == 3 ? null : field == 4 ? source.paymentId() + 1 : source.paymentId(), source.attemptCount(),
                field == 3 ? null : source.nextAttemptAt(), source.failureCode(), items, source.requestedAt(), source.version());
            assertThat(source.hasSameRefundRequest(changed)).as("field %s", field).isFalse();
        }
    }

    @Test
    @DisplayName("수동 환불 확정 — 저장된 REFUND_FAILED 만 REFUNDED(횟수 0, 다음 시각 마이크로초, 실패 코드 비움)로 가고 결정에 직전 실패 코드를 남긴다 (#17 A3)")
    void adminRefundConfirmation() {
        for (String code : List.of("PAYMENT_016", Claim.REFUND_UNCONFIRMED)) {
            Claim failed = requested().retryLater(NOW, MINUTE, HOUR).failRefund(code);
            Claim.Decision decision = new Claim.Decision("결제 관리 화면에서 취소 완료 확인", 9, NOW, code);

            Claim refunded = failed.confirmRefundByAdmin(decision, NOW.plus(LEASE));

            assertThat(refunded.status()).isEqualTo(Claim.Status.REFUNDED);
            assertThat(refunded.attemptCount()).isZero();
            assertThat(refunded.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
            assertThat(refunded.failureCode()).isNull();
            assertThat(refunded.decision()).isEqualTo(decision);
            assertThat(refunded.hasSameRefundRequest(failed)).isTrue();
            assertThat(refunded.version()).isEqualTo(failed.version());
        }
    }

    @Test
    @DisplayName("수동 환불 확정은 실패 코드가 다른 결정 · 환불 실패가 아닌 상태 · 저장 전 · 반품 · 결정 없음을 거부한다")
    void adminRefundConfirmationRejections() {
        Claim failed = requested().failRefund("PAYMENT_016");
        assertThatThrownBy(() -> failed.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_019"), NOW))
            .as("화면이 본 실패와 지금 실패가 다르다").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.confirmRefundByAdmin(null, NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> failed.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_016"), null)).isInstanceOf(NullPointerException.class);
        Claim requested = requested();
        Claim restorationFailed = requested.markRefunded(NOW).failRestoration("PAYMENT_016");
        for (Claim claim : List.of(requested, requested.markRefunded(NOW), requested.markRefunded(NOW).complete(), restorationFailed)) {
            assertThatThrownBy(() -> claim.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_016"), NOW))
                .as(claim.status().name()).isInstanceOf(IllegalStateException.class);
        }
        Claim unsaved = new Claim(failed.id(), failed.orderId(), failed.requestKey(), failed.type(), failed.status(), failed.expectedRefund(), failed.paymentId(),
            0, null, "PAYMENT_016", failed.items(), null, null);
        assertThatThrownBy(() -> unsaved.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_016"), NOW)).isInstanceOf(IllegalStateException.class);
        Claim returned = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);
        assertThatThrownBy(() -> returned.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_016"), NOW))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> returned.completeByAdmin(new Claim.Decision("확인", 9, NOW, "PRODUCT_028"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("복원 생략 종결 — 저장된 RESTORATION_FAILED 만 COMPLETED(다음 시각 · 실패 코드 없음)로 가고 결정에 직전 실패 코드를 남긴다 (#17 A3)")
    void adminCompletion() {
        Claim failed = requested().markRefunded(NOW).failRestoration("PRODUCT_028");
        Claim.Decision decision = new Claim.Decision("재고 조정으로 맞춤", 9, NOW, "PRODUCT_028");

        Claim completed = failed.completeByAdmin(decision);

        assertThat(completed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(completed.nextAttemptAt()).isNull();
        assertThat(completed.failureCode()).isNull();
        assertThat(completed.decision()).isEqualTo(decision);
        assertThat(completed.hasRecordedRefund()).isTrue();
        assertThatThrownBy(() -> failed.completeByAdmin(new Claim.Decision("확인", 9, NOW, "PRODUCT_027"))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> completed.completeByAdmin(decision)).as("이미 종결").isInstanceOf(IllegalStateException.class);
        Claim refundFailed = requested().failRefund("PRODUCT_028");
        assertThatThrownBy(() -> refundFailed.completeByAdmin(decision)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested().completeByAdmin(decision)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.completeByAdmin(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("주문 정리 — 정리 불가 취소는 REFUNDED(횟수 0, 다음 시각 마이크로초) 또는 COMPLETED(다음 시각 없음)로 가고, 실패 코드는 비우며 결정에 직전 실패 코드를 남긴다 (#695)")
    void adminOrderSettlement() {
        Claim unsettled = requested().markRefunded(NOW).retryLater(NOW, MINUTE, HOUR).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);
        Claim.Decision decision = new Claim.Decision("주문 정리", 9, NOW, Claim.ORDER_STATUS_UNEXPECTED);

        Claim reopened = unsettled.settleOrderByAdmin(decision, NOW.plus(LEASE));
        Claim closed = unsettled.closeUnsettledByAdmin(decision);

        assertThat(reopened.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(reopened.attemptCount()).isZero();
        assertThat(reopened.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(reopened.failureCode()).isNull();
        assertThat(reopened.decision()).isEqualTo(decision);
        assertThat(reopened.isAwaitingAttempt()).as("재시도 스케줄러가 복원을 잇는다").isTrue();
        assertThat(reopened.hasSameRefundRequest(unsettled)).isTrue();
        assertThat(reopened.version()).isEqualTo(unsettled.version());
        assertThat(closed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(closed.attemptCount()).isEqualTo(unsettled.attemptCount());
        assertThat(closed.nextAttemptAt()).isNull();
        assertThat(closed.failureCode()).isNull();
        assertThat(closed.decision()).isEqualTo(decision);
        for (Claim settled : List.of(reopened, closed)) {
            assertThat(settled.holdsFulfillment()).as("정리 뒤 출고 보류가 풀린다").isFalse();
            assertThat(settled.isSettledCancellation()).as("환불 기록은 그대로 센다").isTrue();
            assertThat(settled.isUnsettledCancellation()).isFalse();
        }
    }

    @Test
    @DisplayName("주문 정리는 정리 불가 취소 · 반품이 아닌 클레임(다른 복원 실패 · 환불 실패 · 대기 · 끝 · 승인 전 반품) · 저장 전 · 실패 코드가 다른 결정 · 결정 없음을 거부한다")
    void adminOrderSettlementRejections() {
        Claim unsettled = requested().markRefunded(NOW).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);
        Claim.Decision decision = new Claim.Decision("주문 정리", 9, NOW, Claim.ORDER_STATUS_UNEXPECTED);
        Claim returned = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);
        Claim unsaved = new Claim(unsettled.id(), unsettled.orderId(), unsettled.requestKey(), unsettled.type(), unsettled.status(),
            unsettled.expectedRefund(), unsettled.paymentId(), 0, null, Claim.ORDER_STATUS_UNEXPECTED, unsettled.items(), null, null);
        List<Claim> notTargets = List.of(requested(), requested().markRefunded(NOW), requested().markRefunded(NOW).complete(),
            requested().failRefund(Claim.REFUND_UNCONFIRMED), requested().markRefunded(NOW).failRestoration("PRODUCT_028"),
            requested().markRefunded(NOW).failRestoration(Claim.RESTORATION_UNCONFIRMED), returned, unsaved, approvedReturn(true),
            approvedReturn(true).markRefunded(NOW), approvedReturn(true).markRefunded(NOW).failRestoration("PRODUCT_028"));

        for (Claim claim : notTargets) {
            Claim.Decision sameCode = new Claim.Decision("주문 정리", 9, NOW, claim.failureCode() == null ? "PRODUCT_028" : claim.failureCode());
            assertThatThrownBy(() -> claim.settleOrderByAdmin(sameCode, NOW)).as(claim.status() + "/" + claim.failureCode())
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.closeUnsettledByAdmin(sameCode)).as(claim.status() + "/" + claim.failureCode())
                .isInstanceOf(IllegalStateException.class);
        }
        Claim.Decision otherCode = new Claim.Decision("주문 정리", 9, NOW, "PRODUCT_028");
        assertThatThrownBy(() -> unsettled.settleOrderByAdmin(otherCode, NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> unsettled.closeUnsettledByAdmin(otherCode)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> unsettled.settleOrderByAdmin(null, NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> unsettled.settleOrderByAdmin(decision, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> unsettled.closeUnsettledByAdmin(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> unsettled.settleOrderByAdmin(decision, NOW).closeUnsettledByAdmin(decision)).as("이미 정리").isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("반품 주문 정리 (#695 PR-4) — 정리 불가 반품은 승인 기록의 재고로 되돌림을 따른다: 되돌림이면 REFUNDED(lease), 아니면 COMPLETED. 반대 전이는 거부하고 출고 보류는 없다")
    void adminReturnOrderSettlement() {
        Claim.Decision decision = new Claim.Decision("반품 주문 정리", 9, NOW, Claim.ORDER_STATUS_UNEXPECTED);
        Claim restock = approvedReturn(true).markRefunded(NOW).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);
        Claim noRestock = approvedReturn(false).markRefunded(NOW).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);

        for (Claim unsettled : List.of(restock, noRestock)) {
            assertThat(unsettled.isUnsettledReturn()).isTrue();
            assertThat(unsettled.isUnsettled()).isTrue();
            assertThat(unsettled.isUnsettledCancellation()).isFalse();
            assertThat(unsettled.holdsFulfillment()).as("반품은 출고 보류가 아니다").isFalse();
            assertThat(unsettled.isSettledReturn()).as("환불 기록은 반품 수량 · 금액에 이미 들어 있다").isTrue();
        }
        Claim reopened = restock.settleOrderByAdmin(decision, NOW.plus(LEASE));
        assertThat(reopened.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(reopened.attemptCount()).isZero();
        assertThat(reopened.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(reopened.failureCode()).isNull();
        assertThat(reopened.decision()).isEqualTo(decision);
        assertThat(reopened.approval()).isEqualTo(restock.approval());
        assertThat(reopened.requiresRestoration()).isTrue();
        Claim closed = noRestock.closeUnsettledByAdmin(decision);
        assertThat(closed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(closed.nextAttemptAt()).isNull();
        assertThat(closed.failureCode()).isNull();
        assertThat(closed.decision()).isEqualTo(decision);
        assertThat(closed.approval()).isEqualTo(noRestock.approval());
        for (Claim settled : List.of(reopened, closed)) {
            assertThat(settled.isUnsettled()).isFalse();
            assertThat(settled.isSettledReturn()).isTrue();
        }
        assertThatThrownBy(() -> noRestock.settleOrderByAdmin(decision, NOW)).as("재고로 되돌리지 않는 반품은 복원으로 잇지 않는다")
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> restock.closeUnsettledByAdmin(decision)).as("재고로 되돌리기로 한 반품은 복원 없이 닫지 않는다")
            .isInstanceOf(IllegalStateException.class);
        Claim unsettledCancellation = requested().markRefunded(NOW).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);
        assertThat(unsettledCancellation.isUnsettled()).isTrue();
        assertThat(unsettledCancellation.isUnsettledReturn()).isFalse();
        assertThat(unsettledCancellation.closeUnsettledByAdmin(decision).status()).as("출고 뒤 취소는 복원 없이 닫는다").isEqualTo(Claim.Status.COMPLETED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAYMENT_016", "PAYMENT_017", "PAYMENT_019", "PAYMENT_001"})
    @DisplayName("취소 거절 — 결제사가 거절했거나 막힌(016) 저장된 REFUND_FAILED 취소만 REJECTED(다음 시각 · 실패 코드 없음)로 가고, 결제 · 환불액 · 횟수는 두며 결정에 직전 실패 코드를 남긴다 (#17 A4)")
    void rejectCancellation(String code) {
        Claim failed = requested().retryLater(NOW, MINUTE, HOUR).failRefund(code);
        Claim.Decision decision = new Claim.Decision("결제사 콘솔에서 무환불 확인", 9, NOW, code);

        Claim rejected = failed.rejectCancellation(decision);

        assertThat(rejected.status()).isEqualTo(Claim.Status.REJECTED);
        assertThat(rejected.failureCode()).isNull();
        assertThat(rejected.nextAttemptAt()).isNull();
        assertThat(rejected.decision()).isEqualTo(decision);
        assertThat(rejected.decision().previousFailureCode()).isEqualTo(code);
        assertThat(rejected.paymentId()).isEqualTo(failed.paymentId()).isEqualTo(77L);
        assertThat(rejected.expectedRefund()).isEqualTo(failed.expectedRefund());
        assertThat(rejected.attemptCount()).isEqualTo(failed.attemptCount()).isEqualTo(1);
        assertThat(rejected).usingRecursiveComparison().ignoringFields("status", "failureCode", "nextAttemptAt", "decision").isEqualTo(failed);
        assertThat(rejected.hasSameRefundRequest(failed)).isTrue();
        assertThat(rejected.isRejectedCancellation()).isTrue();
        assertThat(rejected.isOpenCancellation()).isFalse();
        assertThat(rejected.isSettledCancellation()).isFalse();
        assertThat(rejected.hasRecordedRefund()).isFalse();
    }

    @Test
    @DisplayName("취소 거절은 결과 미확인 환불 실패 · 환불 대기 · 환불 완료 · 복원 실패 · 완료 · 이미 거절 · 반품 · 저장 전 · 직전 실패 코드가 다른 결정 · 결정 없음을 거부한다 (#17 A4)")
    void rejectCancellationRejections() {
        Claim unconfirmed = requested().failRefund(Claim.REFUND_UNCONFIRMED);
        assertThatThrownBy(() -> unconfirmed.rejectCancellation(new Claim.Decision("확인", 9, NOW, Claim.REFUND_UNCONFIRMED)))
            .as("결과 미확인은 돈이 나갔을 수 있다").isInstanceOf(IllegalStateException.class);

        Claim requested = requested();
        Claim refunded = requested.markRefunded(NOW);
        for (Claim claim : List.of(requested, refunded, refunded.complete(), refunded.failRestoration("PRODUCT_028"))) {
            String previous = claim.failureCode() == null ? "PAYMENT_016" : claim.failureCode();
            assertThatThrownBy(() -> claim.rejectCancellation(new Claim.Decision("확인", 9, NOW, previous))).as(claim.status().name())
                .isInstanceOf(IllegalStateException.class);
        }

        Claim failed = requested().failRefund("PAYMENT_017");
        assertThatThrownBy(() -> failed.rejectCancellation(new Claim.Decision("확인", 9, NOW, "PAYMENT_019")))
            .as("화면이 본 실패와 지금 실패가 다르다").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.rejectCancellation(new Claim.Decision("확인", 9, NOW, null)))
            .as("직전 실패 코드 없는 결정").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.rejectCancellation(null)).isInstanceOf(NullPointerException.class);
        Claim rejected = failed.rejectCancellation(new Claim.Decision("확인", 9, NOW, "PAYMENT_017"));
        assertThatThrownBy(() -> rejected.rejectCancellation(new Claim.Decision("확인", 9, NOW, "PAYMENT_017"))).as("이미 거절")
            .isInstanceOf(IllegalStateException.class);

        // #684 PR-4a — 취소의 막힘(016)은 진짜 거절과 가르지 못해 거절할 수 있다(실행 조건은 payment 무환불 판정)
        Claim blocked = requested().failRefund(Claim.REFUND_BLOCKED_CODE);
        assertThat(blocked.rejectCancellation(new Claim.Decision("확인", 9, NOW, Claim.REFUND_BLOCKED_CODE)).status()).as("취소 막힘")
            .isEqualTo(Claim.Status.REJECTED);

        Claim unsaved = new Claim(failed.id(), failed.orderId(), failed.requestKey(), failed.type(), failed.status(), failed.expectedRefund(), failed.paymentId(),
            0, null, "PAYMENT_017", failed.items(), null, null);
        assertThatThrownBy(() -> unsaved.rejectCancellation(new Claim.Decision("확인", 9, NOW, "PAYMENT_017"))).isInstanceOf(IllegalStateException.class);

        Claim.ReturnApproval approval = new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW);
        for (String code : List.of("PAYMENT_017", Claim.REFUND_BLOCKED_CODE)) {
            Claim failedReturn = returnClaim(Claim.Status.REFUND_FAILED, krw(1_000), 77L, null, code, approval);
            assertThatThrownBy(() -> failedReturn.rejectCancellation(new Claim.Decision("확인", 9, NOW, code))).as("반품 " + code)
                .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> returnRequested().rejectCancellation(new Claim.Decision("확인", 9, NOW, "PAYMENT_016"))).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @EnumSource(Claim.Status.class)
    @DisplayName("거절된 취소 술어는 REJECTED 취소뿐이다 — 거절된 반품 · 다른 상태 취소는 아니다. 거절된 취소는 취소 수량 합산에서 빠진다 (#17 A4)")
    void rejectedCancellationPredicate(Claim.Status status) {
        if (status != Claim.Status.APPROVED) {
            Claim claim = cancellation(status, Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? "PAYMENT_016" : null,
                List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER)));
            assertThat(claim.isRejectedCancellation()).isEqualTo(status == Claim.Status.REJECTED);
            assertThat(claim.reservesCancellationQuantity()).isEqualTo(!claim.isRejectedCancellation());
        }
        boolean approvedOrLater = status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        Claim returnClaim = returnClaim(status, approvedOrLater ? krw(1_000) : null, approvedOrLater ? 77L : null,
            Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? "PAYMENT_016" : null,
            approvedOrLater ? new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW) : null);
        assertThat(returnClaim.isRejectedCancellation()).isFalse();
    }

    @Test
    @DisplayName("고객 전체 취소를 막는 클레임은 결정적 전체 취소 키의 거절된 취소뿐이다 — 고객 키 부분 취소 거절 · 반품 거절 · 열린 취소 · 남의 키는 아니다 (#17 A4 PR-3)")
    void blocksCustomerCancellationOnlyForRejectedFullCancellation() {
        UUID own = Claim.cancellationRequestKey(1);
        List<ClaimItem> items = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));
        Claim rejectedFull = new Claim(2, 1, own, Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(1_000), 77L, 0, null, null, items, NOW, 0L);
        Claim rejectedPartial = new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(1_000), 77L, 0, null, null, items, NOW, 0L);
        Claim rejectedOtherKey = new Claim(2, 1, Claim.cancellationRequestKey(2), Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(1_000), 77L, 0, null, null,
            items, NOW, 0L);
        Claim openFull = new Claim(2, 1, own, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(1_000), 77L, 0, NOW, null, items, NOW, 0L);
        Claim rejectedReturn = new Claim(600, 1, own, Claim.Type.RETURN, Claim.Status.REJECTED, null,
            List.of(new ClaimItem(601, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);

        assertThat(rejectedFull.blocksCustomerCancellation()).isTrue();
        assertThat(rejectedPartial.blocksCustomerCancellation()).isFalse();
        assertThat(rejectedOtherKey.blocksCustomerCancellation()).isFalse();
        assertThat(openFull.blocksCustomerCancellation()).isFalse();
        assertThat(rejectedReturn.blocksCustomerCancellation()).isFalse();
        assertThat(Claim.blocksCustomerCancellation(1, own, Claim.Type.CANCELLATION, Claim.Status.REJECTED)).as("칸 단위 판정도 같다").isTrue();
        assertThat(Claim.blocksCustomerCancellation(2, own, Claim.Type.CANCELLATION, Claim.Status.REJECTED)).as("다른 주문의 결정적 키").isFalse();
    }

    @Test
    @DisplayName("취소 거절로 닫힌 클레임은 영속 어댑터의 취소 수량 합산 상태 집합 밖이다 — 열린 취소 수량으로 세지 않는다(고객 재취소 허용 여부는 PR-2 의 ORDER_055) (#17 A4)")
    void rejectedCancellationLeavesQuantitySum() {
        Claim rejected = requested().failRefund("PAYMENT_019").rejectCancellation(new Claim.Decision("무환불 확인", 9, NOW, "PAYMENT_019"));

        assertThat(Claim.cancellationQuantityReservingStatuses()).doesNotContain(rejected.status());
        assertThat(rejected.reservesCancellationQuantity()).isFalse();
        assertThat(rejected.items()).as("항목 수량은 그대로 남는다 — 합산이 상태로 거른다").isEqualTo(requested().items());
    }

    @Test
    @DisplayName("반품 승인 — 저장된 REQUESTED 반품만 APPROVED 로 가고, 환불액 · 차감액 · 통화는 정책 결과 하나에서, 다음 시각은 now + lease(마이크로초)다 (#17 B1)")
    void approveReturn() {
        Claim requested = returnRequested();

        Claim approved = requested.approveReturn(paidOrder(), 77L, new ReturnRefundPolicy.Refund(10_000, 3_000, CurrencyCode.KRW, CUSTOMER), true, 9, NOW, LEASE);

        assertThat(approved.status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(approved.expectedRefund()).as("정책 금액 − 차감액").isEqualTo(krw(7_000));
        assertThat(approved.paymentId()).isEqualTo(77L);
        assertThat(approved.approval()).isEqualTo(new Claim.ReturnApproval(CUSTOMER, true, krw(3_000), 9, NOW));
        assertThat(approved.approval().approvedAt()).isEqualTo(Instant.parse("2026-11-06T00:00:00.123456Z"));
        assertThat(approved.attemptCount()).isZero();
        assertThat(approved.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(approved.failureCode()).isNull();
        assertThat(approved.isAwaitingAttempt()).isTrue();
        assertThat(approved.isAwaitingRefund()).isTrue();
        assertThat(approved.hasRecordedRefund()).isFalse();
        assertThat(approved.refundDeadlineBase()).as("반품의 결제 취소 키 기한은 승인 시각부터").isEqualTo(approved.approval().approvedAt());
        assertThat(approved).usingRecursiveComparison().comparingOnlyFields("id", "orderId", "requestKey", "type", "items", "requestedAt", "version")
            .isEqualTo(requested);
    }

    @Test
    @DisplayName("반품 승인은 반품 · 저장된 REQUESTED · 이 반품의 저장된 주문 · 0보다 큰 환불액(정책 − 차감) · 주문 통화 · 결제 총액 이하 · 양수 lease 만 받는다")
    void approveReturnRejections() {
        Claim requested = returnRequested();
        Order order = paidOrder();
        ReturnRefundPolicy.Refund refund = new ReturnRefundPolicy.Refund(100, 0, CurrencyCode.KRW, CUSTOMER);

        assertThatThrownBy(() -> requested.approveReturn(order, 77L, new ReturnRefundPolicy.Refund(100, 100, CurrencyCode.KRW, CUSTOMER), true, 9, NOW, LEASE))
            .as("정책 금액 = 차감액이면 0 원").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, new ReturnRefundPolicy.Refund(-1_000, 0, CurrencyCode.KRW, CUSTOMER), true, 9, NOW, LEASE))
            .as("음수 정책 금액").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, new ReturnRefundPolicy.Refund(100, 0, CurrencyCode.USD, CUSTOMER), true, 9, NOW, LEASE))
            .as("주문과 다른 통화").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, new ReturnRefundPolicy.Refund(28_001, 1, CurrencyCode.KRW, CUSTOMER), true, 9, NOW, LEASE))
            .as("결제 총액 28,000 을 넘는 정책 금액").isInstanceOf(IllegalArgumentException.class);
        assertThat(requested.approveReturn(order, 77L, new ReturnRefundPolicy.Refund(28_000, 0, CurrencyCode.KRW, CUSTOMER), true, 9, NOW, LEASE).expectedRefund())
            .as("결제 총액까지는 받는다").isEqualTo(krw(28_000));
        assertThatThrownBy(() -> requested.approveReturn(order, 0L, refund, true, 9, NOW, LEASE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, refund, true, 0, NOW, LEASE)).as("승인자 0").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, refund, true, 9, NOW, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        Order other = new Order(2L, order.memberId(), order.status(), order.quote(), order.itemIds(), order.shippingAddress(), order.stockReservationId(),
            order.paymentDueAt(), null, null, Instant.EPOCH, 2L);
        assertThatThrownBy(() -> requested.approveReturn(other, 77L, refund, true, 9, NOW, LEASE)).as("다른 주문").isInstanceOf(IllegalArgumentException.class);
        Order missingItem = new Order(1L, order.memberId(), order.status(), order.quote(), List.of(98L, 99L), order.shippingAddress(), order.stockReservationId(),
            order.paymentDueAt(), null, null, Instant.EPOCH, 2L);
        assertThatThrownBy(() -> requested.approveReturn(missingItem, 77L, refund, true, 9, NOW, LEASE)).as("주문에 없는 항목")
            .isInstanceOf(IllegalArgumentException.class);
        Order unsavedOrder = new Order(1L, order.memberId(), order.status(), order.quote(), order.itemIds(), order.shippingAddress(), order.stockReservationId(),
            order.paymentDueAt(), null, null, null, null);
        assertThatThrownBy(() -> requested.approveReturn(unsavedOrder, 77L, refund, true, 9, NOW, LEASE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requested.approveReturn(null, 77L, refund, true, 9, NOW, LEASE)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, null, true, 9, NOW, LEASE)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, refund, true, 9, null, LEASE)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> requested.approveReturn(order, 77L, refund, true, 9, NOW, null)).isInstanceOf(NullPointerException.class);
        Claim approved = requested.approveReturn(order, 77L, refund, true, 9, NOW, LEASE);
        assertThatThrownBy(() -> approved.approveReturn(order, 77L, refund, true, 9, NOW, LEASE)).as("이미 승인").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested.rejectReturn(REJECTION).approveReturn(order, 77L, refund, true, 9, NOW, LEASE)).as("거절 뒤")
            .isInstanceOf(IllegalStateException.class);
        Claim unsaved = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, requested.items(), null, null);
        assertThatThrownBy(() -> unsaved.approveReturn(order, 77L, refund, true, 9, NOW, LEASE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested().approveReturn(order, 77L, refund, true, 9, NOW, LEASE)).as("취소 클레임").isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("반품 거절 — 저장된 REQUESTED 반품만 REJECTED(끝 — 다음 시각 · 결제 · 승인 없음)로 간다. 취소 클레임 · 거절 뒤 · 저장 전은 거절하지 않는다 (#17 B1)")
    void rejectReturn() {
        Claim requested = returnRequested();

        Claim rejected = requested.rejectReturn(REJECTION);

        assertThat(rejected.status()).isEqualTo(Claim.Status.REJECTED);
        assertThat(rejected.paymentId()).isNull();
        assertThat(rejected.approval()).isNull();
        assertThat(rejected.nextAttemptAt()).isNull();
        assertThat(rejected.isAwaitingAttempt()).isFalse();
        assertThat(rejected.isAwaitingRefund()).isFalse();
        assertThat(rejected.hasRecordedRefund()).isFalse();
        assertThat(rejected.version()).isEqualTo(requested.version());
        assertThatThrownBy(() -> rejected.rejectReturn(REJECTION)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requested().rejectReturn(REJECTION)).isInstanceOf(IllegalStateException.class);
        Claim unsaved = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, requested.items(), null, null);
        assertThatThrownBy(() -> unsaved.rejectReturn(REJECTION)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("반품 거절은 운영자 결정(사유 · 결정자 · 시각)을 싣는다 — 직전 실패 코드가 있는 결정 · 결정 없음은 거부한다 (#17 B2c)")
    void rejectReturnStoresDecision() {
        Claim requested = returnRequested();

        Claim rejected = requested.rejectReturn(REJECTION);

        assertThat(rejected.decision()).isEqualTo(REJECTION);
        assertThat(rejected.decision().previousFailureCode()).isNull();
        assertThat(rejected.failureCode()).isNull();
        assertThatThrownBy(() -> requested.rejectReturn(new Claim.Decision("검수 불합격", 9, NOW, "PAYMENT_016")))
            .as("거절에는 직전 실패가 없다").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> requested.rejectReturn(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> requested().rejectReturn(REJECTION)).as("취소 클레임").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> approvedReturn(true).rejectReturn(REJECTION)).as("승인 뒤").isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("반품 결정 대기는 반품 접수(REQUESTED)뿐이다 — 승인 · 거절 뒤 반품과 취소 접수는 아니다 (#17 B2c)")
    void awaitingReturnDecisionIsRequestedReturnOnly() {
        Claim requested = returnRequested();

        assertThat(requested.isAwaitingReturnDecision()).isTrue();
        assertThat(requested.rejectReturn(REJECTION).isAwaitingReturnDecision()).isFalse();
        assertThat(approvedReturn(true).isAwaitingReturnDecision()).isFalse();
        assertThat(requested().isAwaitingReturnDecision()).as("취소 REQUESTED").isFalse();
    }

    @Test
    @DisplayName("반품 승인은 환불액을 계산한 귀책(Refund#fault)을 승인 기록에 저장한다 — 차감액을 바꿔도 귀책은 그대로, 귀책 없는 결과는 만들 수 없다 (#17 B2c)")
    void approveReturnStoresFaultOfRefund() {
        Claim requested = returnRequested();
        ReturnRefundPolicy.Refund refund = new ReturnRefundPolicy.Refund(10_000, 0, CurrencyCode.KRW, ReturnRefundPolicy.Fault.SELLER).withDeduction(krw(3_000));

        Claim approved = requested.approveReturn(paidOrder(), 77L, refund, false, 9, NOW, LEASE);

        assertThat(refund.fault()).isEqualTo(ReturnRefundPolicy.Fault.SELLER);
        assertThat(approved.approval().fault()).isEqualTo(ReturnRefundPolicy.Fault.SELLER);
        assertThat(approved.approval()).isEqualTo(new Claim.ReturnApproval(ReturnRefundPolicy.Fault.SELLER, false, krw(3_000), 9, NOW));
        assertThatThrownBy(() -> new ReturnRefundPolicy.Refund(10_000, 0, CurrencyCode.KRW, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Claim.ReturnApproval(null, true, krw(0), 9, NOW)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("대기 판정은 유형을 본다 — 환불 대기는 취소 REQUESTED · 반품 APPROVED, 복원 대기는 둘 다 REFUNDED 다")
    void awaitingAttemptDependsOnType() {
        for (Claim.Status status : Claim.Status.values()) {
            assertThat(Claim.Type.CANCELLATION.isAwaitingAttempt(status)).as("취소 %s", status)
                .isEqualTo(status == Claim.Status.REQUESTED || status == Claim.Status.REFUNDED);
            assertThat(Claim.Type.RETURN.isAwaitingAttempt(status)).as("반품 %s", status)
                .isEqualTo(status == Claim.Status.APPROVED || status == Claim.Status.REFUNDED);
        }
        assertThat(returnRequested().isAwaitingAttempt()).as("승인 전 반품은 시도 대상이 아니다").isFalse();
        assertThat(returnRequested().isAwaitingRefund()).isFalse();
        assertThat(requested().isAwaitingAttempt()).isTrue();
        assertThat(requested().isAwaitingRefund()).isTrue();
        assertThat(requested().markRefunded(NOW).isAwaitingRefund()).isFalse();
        assertThat(requested().refundDeadlineBase()).as("취소의 기한 기준은 접수 시각").isEqualTo(NOW);
        assertThatThrownBy(() -> returnRequested().refundDeadlineBase()).as("승인 전 반품은 기준이 없다").isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @EnumSource(Claim.Status.class)
    @DisplayName("반품 불변식 — 승인 이후(REQUESTED · REJECTED 밖)는 결제 · 승인 기록 · 0보다 큰 환불액이 있고, 다음 시각 · 실패 코드는 상태를 따른다. DB check 와 같다")
    void returnColumnsFollowStatus(Claim.Status status) {
        boolean approvedOrLater = status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        Instant next = Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null;
        String code = status.isFailed() ? "PAYMENT_016" : null;
        Long payment = approvedOrLater ? 77L : null;
        Claim.ReturnApproval approval = approvedOrLater ? new Claim.ReturnApproval(CUSTOMER, true, krw(500), 9, NOW) : null;
        Money refund = approvedOrLater ? krw(1_000) : null;

        assertThat(returnClaim(status, refund, payment, next, code, approval).status()).isEqualTo(status);
        assertThatThrownBy(() -> returnClaim(status, refund, payment, next == null ? NOW : null, code, approval)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> returnClaim(status, refund, payment, next, code == null ? "PAYMENT_016" : null, approval))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> returnClaim(status, refund, payment == null ? 77L : null, next, code, approval)).isInstanceOf(IllegalArgumentException.class);
        Claim.ReturnApproval flipped = approval == null ? new Claim.ReturnApproval(CUSTOMER, true, krw(500), 9, NOW) : null;
        assertThatThrownBy(() -> returnClaim(status, refund, payment, next, code, flipped)).isInstanceOf(IllegalArgumentException.class);
        if (approvedOrLater) {
            assertThatThrownBy(() -> returnClaim(status, null, payment, next, code, approval)).as("환불액 없음").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> returnClaim(status, krw(0), payment, next, code, approval)).as("0 원").isInstanceOf(IllegalArgumentException.class);
            Claim.ReturnApproval usd = new Claim.ReturnApproval(CUSTOMER, true, Money.of(1, CurrencyCode.USD), 9, NOW);
            assertThatThrownBy(() -> returnClaim(status, refund, payment, next, code, usd)).as("차감 통화").isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("취소 클레임은 APPROVED · 승인 기록을 두지 않는다 — 거절 상태 취소는 막지 않는다(취소 거절 A4 의 결과)")
    void typeSpecificInvariants() {
        List<ClaimItem> items = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));
        assertThatThrownBy(() -> cancellation(Claim.Status.APPROVED, NOW, null, items)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(1_000), 77L, 0, NOW, null, null,
            new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW), items, NOW, 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThat(cancellation(Claim.Status.REJECTED, null, null, items).status()).isEqualTo(Claim.Status.REJECTED);
    }

    @Test
    @DisplayName("운영자 결정은 DB ck_claim_admin_decision 과 같다 — 접수 반품에는 없고, 직전 실패 코드 없는 결정은 거절에만 있다. B2 가 쓴 반품 결정은 읽을 수 있다 (#17 B1)")
    void decisionShapeMatchesDatabase() {
        Claim.Decision withCode = new Claim.Decision("검수 확인", 9, NOW, "PAYMENT_016");
        Claim.Decision rejection = new Claim.Decision("검수 불합격", 9, NOW, null);
        List<ClaimItem> returnItems = returnRequested().items();
        List<ClaimItem> cancelItems = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));

        assertThatThrownBy(() -> new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, null, 0, null, null, withCode,
            returnItems, NOW, 0L)).as("접수 반품의 결정").isInstanceOf(IllegalArgumentException.class);
        Claim rejectedReturn = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REJECTED, null, null, 0, null, null, rejection,
            returnItems, NOW, 0L);
        assertThat(rejectedReturn.decision()).as("B2 거절 사유(직전 실패 코드 없음)를 읽는다 — B2 → B1 롤백").isEqualTo(rejection);
        assertThat(rejectedReturn.reservesReturnQuantity()).isFalse();
        Claim failedReturn = returnClaim(Claim.Status.REFUND_FAILED, krw(1_000), 77L, null, "PAYMENT_016", new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW));
        assertThat(new Claim(failedReturn.id(), failedReturn.orderId(), failedReturn.requestKey(), failedReturn.type(), failedReturn.status(),
            failedReturn.expectedRefund(), failedReturn.paymentId(), 0, null, "PAYMENT_016", withCode, failedReturn.approval(), failedReturn.items(), NOW, 0L)
            .decision()).as("승인 뒤 반품의 수습 결정").isEqualTo(withCode);
        assertThatThrownBy(() -> new Claim(failedReturn.id(), failedReturn.orderId(), failedReturn.requestKey(), failedReturn.type(), failedReturn.status(),
            failedReturn.expectedRefund(), failedReturn.paymentId(), 0, null, "PAYMENT_016", rejection, failedReturn.approval(), failedReturn.items(), NOW, 0L))
            .as("거절이 아닌 반품의 실패 코드 없는 결정").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(1_000), 77L, 0, NOW, null, rejection,
            cancelItems, NOW, 0L)).as("거절이 아닌 취소의 실패 코드 없는 결정").isInstanceOf(IllegalArgumentException.class);
        assertThat(new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REJECTED, krw(1_000), 77L, 0, null, null, rejection,
            cancelItems, NOW, 0L).decision()).as("취소 거절 결정(A4)").isEqualTo(rejection);
        assertThat(new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(1_000), 77L, 0, NOW, null, withCode,
            cancelItems, NOW, 0L).decision()).as("취소 클레임 결정은 그대로").isEqualTo(withCode);
    }

    @ParameterizedTest
    @EnumSource(Claim.Status.class)
    @DisplayName("반품 술어 — 수량을 잡는 반품 = 정산된 반품 + 열린 반품(서로 겹치지 않음) = 거절 밖 전부, 환불 진행 중은 승인 · 환불 실패. 취소 클레임은 모두 아니다")
    void returnPredicates(Claim.Status status) {
        boolean approvedOrLater = status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        Claim claim = returnClaim(status, approvedOrLater ? krw(1_000) : null, approvedOrLater ? 77L : null, Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null,
            status.isFailed() ? "PAYMENT_016" : null, approvedOrLater ? new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW) : null);

        assertThat(claim.reservesReturnQuantity()).isEqualTo(status != Claim.Status.REJECTED)
            .isEqualTo(Claim.returnQuantityReservingStatuses().contains(status)).isEqualTo(claim.isSettledReturn() || claim.isOpenReturn());
        assertThat(claim.isSettledReturn() && claim.isOpenReturn()).isFalse();
        assertThat(claim.isSettledReturn()).isEqualTo(claim.hasRecordedRefund());
        assertThat(claim.isOpenReturn()).isEqualTo(status == Claim.Status.REQUESTED || status == Claim.Status.APPROVED || status == Claim.Status.REFUND_FAILED);
        assertThat(claim.isReturnRefundInFlight()).isEqualTo(status == Claim.Status.APPROVED || status == Claim.Status.REFUND_FAILED);
        if (status != Claim.Status.APPROVED) {
            Claim cancellation = cancellation(status, Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? "PAYMENT_016" : null,
                List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER)));
            assertThat(List.of(cancellation.reservesReturnQuantity(), cancellation.isSettledReturn(), cancellation.isOpenReturn(),
                cancellation.isReturnRefundInFlight())).containsOnly(false);
        }
    }

    @Test
    @DisplayName("반품 승인 기록 — 관리자 양수 · 차감액 · 시각이 있어야 하고 시각은 마이크로초로 자른다")
    void returnApprovalValidation() {
        assertThat(new Claim.ReturnApproval(CUSTOMER, false, krw(0), 1, NOW).approvedAt()).isEqualTo(Instant.parse("2026-11-06T00:00:00.123456Z"));
        assertThatThrownBy(() -> new Claim.ReturnApproval(CUSTOMER, true, krw(0), 0, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Claim.ReturnApproval(CUSTOMER, true, null, 1, NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Claim.ReturnApproval(CUSTOMER, true, krw(0), 1, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("승인된 반품의 성공 수명 — APPROVED → REFUNDED(횟수 0, 다음 시각 마이크로초) → COMPLETED. 결제 · 환불액 · 승인 기록은 그대로다 (#17 B2a)")
    void approvedReturnSuccessLifecycle() {
        Claim approved = approvedReturn(true).retryLater(NOW, MINUTE, HOUR);

        Claim refunded = approved.markRefunded(NOW.plus(LEASE));
        Claim confirmed = approved.markConfirmedRefund(NOW.plus(LEASE));
        Claim completed = refunded.complete();

        assertThat(approved.status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(approved.attemptCount()).isEqualTo(1);
        assertThat(refunded.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(refunded.attemptCount()).as("복원 단계 횟수는 0 부터").isZero();
        assertThat(refunded.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(refunded.requiresRestoration()).isTrue();
        assertThat(refunded.isSettledReturn()).isTrue();
        assertThat(confirmed).isEqualTo(refunded);
        assertThat(refunded.markRefunded(NOW)).as("이미 REFUNDED 면 그대로").isSameAs(refunded);
        assertThat(completed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(completed.nextAttemptAt()).isNull();
        assertThat(completed.complete()).isSameAs(completed);
        for (Claim claim : List.of(refunded, completed)) {
            assertThat(claim).usingRecursiveComparison().comparingOnlyFields("id", "orderId", "requestKey", "type", "expectedRefund", "paymentId", "approval",
                "items", "requestedAt", "version").isEqualTo(approved);
        }
    }

    @Test
    @DisplayName("재고로 되돌리지 않는 반품(restock=false)은 복원 대상이 아니라 환불 기록 때 REFUNDED 를 거쳐 바로 COMPLETED 다 — 취소는 늘 복원한다 (#17 B2a)")
    void returnWithoutRestockSkipsRestoration() {
        Claim refunded = approvedReturn(false).markConfirmedRefund(NOW);

        assertThat(refunded.requiresRestoration()).isFalse();
        assertThat(refunded.complete().status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(approvedReturn(true).requiresRestoration()).isTrue();
        assertThat(returnRequested().requiresRestoration()).as("승인 전 반품은 아직 복원을 정하지 않았다").isFalse();
        assertThat(requested().requiresRestoration()).isTrue();
    }

    @Test
    @DisplayName("승인된 반품의 실패 · 재시도 — 환불 거절 APPROVED → REFUND_FAILED, 복원 거절 REFUNDED → RESTORATION_FAILED, 미확정 환불 실패만 늦은 성공을 받는다 (#17 B2a)")
    void approvedReturnFailures() {
        Claim approved = approvedReturn(true);

        Claim refundFailed = approved.failRefund("PAYMENT_016");
        Claim unconfirmed = approved.failRefund(Claim.REFUND_UNCONFIRMED);
        Claim restorationFailed = approved.markRefunded(NOW).failRestoration("PRODUCT_028");

        assertThat(refundFailed.status()).isEqualTo(Claim.Status.REFUND_FAILED);
        assertThat(refundFailed.failureCode()).isEqualTo("PAYMENT_016");
        assertThat(refundFailed.nextAttemptAt()).isNull();
        // #17 B2b — 반품의 PAYMENT_016 은 같은 결제의 다른 환불에 막힌 것일 수 있어 거절이 아니라 막힘이다. 다른 종결 코드는 취소와 같은 거절이다
        assertThat(refundFailed.isRefundRejected()).as("반품의 016 은 거절이 아니다").isFalse();
        assertThat(refundFailed.isRefundWaiting()).isTrue();
        assertThat(approved.failRefund("PAYMENT_017").isRefundRejected()).as("그 밖의 결제사 거절은 반품도 같다").isTrue();
        assertThat(approved.failRefund("PAYMENT_017").isRefundWaiting()).isFalse();
        assertThat(unconfirmed.isRefundRejected()).isFalse();
        assertThat(unconfirmed.markRefunded(NOW).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThatThrownBy(() -> refundFailed.markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThat(refundFailed.markConfirmedRefund(NOW).status()).as("확정 성공 증거는 실패 코드보다 우선").isEqualTo(Claim.Status.REFUNDED);
        assertThat(restorationFailed.status()).isEqualTo(Claim.Status.RESTORATION_FAILED);
        assertThat(restorationFailed.failureCode()).isEqualTo("PRODUCT_028");
        assertThat(restorationFailed.isSettledReturn()).isTrue();
        assertThatThrownBy(() -> approved.failRestoration("PRODUCT_028")).as("환불 전 복원 실패는 없다").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> approved.complete()).as("환불 전 완료는 없다").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> refundFailed.failRefund("PAYMENT_016")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("승인된 반품의 재시도 · 선점은 환불 대기(APPROVED) · 복원 대기(REFUNDED)에서 상태를 두고 횟수 · 다음 시각만 바꾼다 (#17 B2a)")
    void approvedReturnRetryAndHold() {
        Claim approved = approvedReturn(true);
        Instant until = NOW.plus(LEASE);

        Claim retried = approved.retryLater(NOW, MINUTE, HOUR).retryLater(NOW, MINUTE, HOUR);
        Claim held = retried.holdUntil(until);
        Claim refundedHeld = approved.markRefunded(NOW).retryLater(NOW, MINUTE, HOUR).holdUntil(until);

        assertThat(retried.status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(retried.attemptCount()).isEqualTo(2);
        assertThat(retried.nextAttemptAt()).as("1분 × 2^1").isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(held.status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(held.attemptCount()).isEqualTo(2);
        assertThat(held.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(refundedHeld.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(refundedHeld.attemptCount()).isEqualTo(1);
        assertThat(approved.hasSameRefundRequest(held)).as("선점 · 재시도 뒤에도 같은 환불 요청").isTrue();
        assertThat(approved.hasSameRefundRequest(approved.failRefund("PAYMENT_016"))).isTrue();
        Claim otherPayment = returnRequested().approveReturn(paidOrder(), 78L, new ReturnRefundPolicy.Refund(10_000, 3_000, CurrencyCode.KRW, CUSTOMER), true, 9, NOW,
            LEASE);
        assertThat(approved.hasSameRefundRequest(otherPayment)).as("다른 결제").isFalse();
        assertThatThrownBy(() -> approved.markRefunded(NOW).complete().holdUntil(until)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> approved.failRefund("PAYMENT_016").retryLater(NOW, MINUTE, HOUR)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("승인 전 · 거절된 반품은 환불 수명 전이를 하지 않는다. 승인된 반품의 다시 열기 · 수동 결정은 #17 B2b 에서 열렸다")
    void returnTransitionsRequireApprovalAndRecoveryStaysCancellationOnly() {
        Claim requested = returnRequested();
        Claim rejected = requested.rejectReturn(REJECTION);
        for (Claim claim : List.of(requested, rejected)) {
            assertThat(claim.isAwaitingRefund()).as(claim.status().name()).isFalse();
            assertThatThrownBy(() -> claim.markRefunded(NOW)).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.markConfirmedRefund(NOW)).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.failRefund("PAYMENT_016")).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.retryLater(NOW, MINUTE, HOUR)).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.holdUntil(NOW)).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> claim.complete()).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
        }
        Claim refundFailed = approvedReturn(true).failRefund(Claim.REFUND_UNCONFIRMED);
        Claim restorationFailed = approvedReturn(true).markRefunded(NOW).failRestoration("PRODUCT_028");
        // #17 B2b — 승인된 반품의 수습 전이가 열렸다(자격은 ClaimAdminRecoveryPolicy 가 먼저 본다). 승인 전 · 거절 반품은 위에서처럼 여전히 막힌다
        assertThat(refundFailed.reopen(NOW, 0).status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(refundFailed.confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, Claim.REFUND_UNCONFIRMED), NOW).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(restorationFailed.completeByAdmin(new Claim.Decision("확인", 9, NOW, "PRODUCT_028")).status()).isEqualTo(Claim.Status.COMPLETED);
        for (Claim claim : List.of(requested, rejected)) {
            assertThatThrownBy(() -> claim.reopen(NOW, 0)).as(claim.status().name()).isInstanceOf(IllegalStateException.class);
        }
        assertThat(Claim.Type.CANCELLATION.awaitingAttemptStatuses()).containsExactlyInAnyOrder(Claim.Status.REQUESTED, Claim.Status.REFUNDED);
        assertThat(Claim.Type.RETURN.awaitingAttemptStatuses()).containsExactlyInAnyOrder(Claim.Status.APPROVED, Claim.Status.REFUNDED);
        assertThat(requested.awaitingRefundStatus()).isEqualTo(Claim.Status.APPROVED);
        assertThat(requested().awaitingRefundStatus()).isEqualTo(Claim.Status.REQUESTED);
    }

    @Test
    @DisplayName("환불 지문은 유형도 본다 — 같은 아이디 · 결제 · 금액이어도 취소와 반품은 다른 요청이다 (#17 B2a)")
    void refundFingerprintSeparatesTypes() {
        Claim approved = approvedReturn(true);
        Claim cancellation = new Claim(approved.id(), approved.orderId(), approved.requestKey(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED,
            approved.expectedRefund(), approved.paymentId(), 0, NOW, null, List.of(new ClaimItem(601, 11, 1, ClaimItem.Reason.ORDER_MISTAKE)), NOW, 3L);

        assertThat(approved.hasSameRefundRequest(cancellation)).isFalse();
        assertThat(cancellation.hasSameRefundRequest(approved)).isFalse();
    }

    @Test
    @DisplayName("반품 수습 전이 — 막힘(016) · 미확인 환불 실패는 APPROVED 로, 복원 실패는 REFUNDED 로 다시 열고, 그 밖의 거절은 다시 열지 않는다. 수동 확정 · 종결도 반품을 받는다 (#17 B2b)")
    void returnRecoveryTransitions() {
        Claim approved = approvedReturn(true);
        Instant until = NOW.plus(LEASE);

        Claim waiting = approved.failRefund(Claim.REFUND_BLOCKED_CODE).reopen(until, 5);
        assertThat(waiting.status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(waiting.failureCode()).isNull();
        assertThat(waiting.attemptCount()).isEqualTo(5);
        assertThat(waiting.nextAttemptAt()).isEqualTo(until.truncatedTo(ChronoUnit.MICROS));
        assertThat(waiting.approval()).as("승인 기록은 그대로").isEqualTo(approved.approval());
        assertThat(approved.failRefund(Claim.REFUND_UNCONFIRMED).reopen(until, 0).status()).isEqualTo(Claim.Status.APPROVED);
        assertThat(approved.markRefunded(NOW).failRestoration("PRODUCT_028").reopen(until, 0).status()).isEqualTo(Claim.Status.REFUNDED);
        Claim rejected = approved.failRefund("PAYMENT_017");
        assertThatThrownBy(() -> rejected.reopen(until, 0)).isInstanceOf(IllegalStateException.class);

        Claim confirmed = rejected.confirmRefundByAdmin(new Claim.Decision("콘솔 환불 확인", 9, NOW, "PAYMENT_017"), until);
        assertThat(confirmed.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(confirmed.failureCode()).isNull();
        assertThat(confirmed.decision().previousFailureCode()).isEqualTo("PAYMENT_017");
        assertThat(approvedReturn(false).failRefund("PAYMENT_017").confirmRefundByAdmin(new Claim.Decision("확인", 9, NOW, "PAYMENT_017"), until)
            .complete().status()).as("재고로 되돌리지 않는 반품은 확정과 함께 완료로 닫을 수 있다").isEqualTo(Claim.Status.COMPLETED);

        Claim restorationFailed = approved.markRefunded(NOW).failRestoration("PRODUCT_028");
        Claim completed = restorationFailed.completeByAdmin(new Claim.Decision("재고 조정 완료", 9, NOW, "PRODUCT_028"));
        assertThat(completed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(completed.nextAttemptAt()).isNull();
        assertThat(completed.isSettledReturn()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(Claim.Status.class)
    @DisplayName("취소 술어 — 수량을 잡는 취소 = 정산된 취소 + 열린 취소(서로 겹치지 않음) = 거절 밖 전부, 열린 취소는 환불 대기 · 환불 실패. 반품 클레임은 모두 아니다 (#684)")
    void cancellationPredicates(Claim.Status status) {
        if (status != Claim.Status.APPROVED) {
            Claim claim = cancellation(status, Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? "PAYMENT_016" : null,
                List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER)));

            assertThat(claim.reservesCancellationQuantity()).isEqualTo(status != Claim.Status.REJECTED)
                .isEqualTo(Claim.cancellationQuantityReservingStatuses().contains(status)).isEqualTo(claim.isSettledCancellation() || claim.isOpenCancellation());
            assertThat(claim.isSettledCancellation() && claim.isOpenCancellation()).isFalse();
            assertThat(claim.isSettledCancellation()).isEqualTo(claim.hasRecordedRefund())
                .isEqualTo(status == Claim.Status.REFUNDED || status == Claim.Status.RESTORATION_FAILED || status == Claim.Status.COMPLETED);
            assertThat(claim.isOpenCancellation()).isEqualTo(status == Claim.Status.REQUESTED || status == Claim.Status.REFUND_FAILED);
        }
        boolean approvedOrLater = status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        Claim returnClaim = returnClaim(status, approvedOrLater ? krw(1_000) : null, approvedOrLater ? 77L : null,
            Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? "PAYMENT_016" : null,
            approvedOrLater ? new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW) : null);
        assertThat(List.of(returnClaim.reservesCancellationQuantity(), returnClaim.isSettledCancellation(), returnClaim.isOpenCancellation())).containsOnly(false);
        assertThat(Claim.cancellationQuantityReservingStatuses()).isEqualTo(Claim.returnQuantityReservingStatuses());
    }

    @ParameterizedTest
    @EnumSource(Claim.Status.class)
    @DisplayName("출고 보류 판정 (#695 PR-1) — 취소는 환불 대기 · 환불 실패 · 정리 불가 복원 실패(ORDER_STATUS_UNEXPECTED)만 막는다. 다른 복원 실패 코드 · 반품(정리 불가 포함)은 막지 않는다")
    void holdsFulfillmentTable(Claim.Status status) {
        if (status != Claim.Status.APPROVED) {
            Instant next = Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null;
            List<ClaimItem> items = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));
            List<String> failureCodes = status.isFailed()
                ? List.of(Claim.ORDER_STATUS_UNEXPECTED, "PRODUCT_028", "PAYMENT_016", Claim.REFUND_UNCONFIRMED, Claim.RESTORATION_UNCONFIRMED)
                : Collections.singletonList(null);
            for (String failureCode : failureCodes) {
                Claim claim = cancellation(status, next, failureCode, items);
                boolean unsettled = status == Claim.Status.RESTORATION_FAILED && Claim.ORDER_STATUS_UNEXPECTED.equals(failureCode);
                boolean open = status == Claim.Status.REQUESTED || status == Claim.Status.REFUND_FAILED;

                assertThat(claim.isUnsettledCancellation()).as("%s / %s", status, failureCode).isEqualTo(unsettled).isEqualTo(claim.isUnsettled());
                assertThat(claim.isUnsettledReturn()).isFalse();
                assertThat(claim.holdsFulfillment()).as("%s / %s", status, failureCode).isEqualTo(open || unsettled)
                    .isEqualTo(claim.isOpenCancellation() || claim.isUnsettledCancellation());
                assertThat(Claim.openCancellationStatuses().contains(status)).as("질의 상태 집합 = 열린 취소 판정").isEqualTo(claim.isOpenCancellation());
            }
        }
        boolean approvedOrLater = status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        Claim returnClaim = returnClaim(status, approvedOrLater ? krw(1_000) : null, approvedOrLater ? 77L : null,
            Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null, status.isFailed() ? Claim.ORDER_STATUS_UNEXPECTED : null,
            approvedOrLater ? new Claim.ReturnApproval(CUSTOMER, true, krw(0), 9, NOW) : null);
        assertThat(returnClaim.holdsFulfillment()).as("반품은 정리 불가여도 출고 보류가 아니다 — 이미 출고 · 배송됐다 (#695 PR-4)").isFalse();
        assertThat(returnClaim.isUnsettledCancellation()).isFalse();
        assertThat(returnClaim.isUnsettledReturn()).as("반품 정리 불가 판정").isEqualTo(status == Claim.Status.RESTORATION_FAILED).isEqualTo(returnClaim.isUnsettled());
    }

    @Test
    @DisplayName("정리 불가 코드는 취소 엔진이 RESTORATION_FAILED 로 닫을 때 쓰는 값과 같다 — 도메인은 application 상수를 참조하지 않아 같은 값을 따로 둔다 (#695)")
    void unsettledFailureCodeMatchesEngine() {
        assertThat(Claim.ORDER_STATUS_UNEXPECTED).isEqualTo(OrderCancellationProcessor.ORDER_STATUS_UNEXPECTED);
        Claim unsettled = requested().markRefunded(NOW).failRestoration(Claim.ORDER_STATUS_UNEXPECTED);
        assertThat(unsettled.holdsFulfillment()).isTrue();
        assertThat(unsettled.hasRecordedRefund()).as("환불은 기록됐다 — 정산된 취소로도 센다").isTrue();
        assertThat(requested().markRefunded(NOW).complete().holdsFulfillment()).as("정상 완료는 막지 않는다").isFalse();
        assertThat(requested().markRefunded(NOW).holdsFulfillment()).as("복원 대기는 막지 않는다 — 정리 뒤 남은 수량은 출고한다").isFalse();
    }

    @Test
    @DisplayName("항목별 수량 취소 클레임 — 0 수량 줄은 빼고 주문 줄 순서로 항목 아이디를 발급하며, 받은 요청 키 · 환불액 · 결제 · 다음 시각(now + lease)을 싣는다 (#684)")
    void requestPartialCancellation() {
        Order order = paidOrder();
        long a = order.itemIds().get(0);
        long b = order.itemIds().get(1);
        AtomicLong ids = new AtomicLong(500);
        UUID key = UUID.fromString("00000000-0000-0000-0000-000000000684");
        Map<Long, Integer> quantities = new HashMap<>();
        quantities.put(a, 0);
        quantities.put(b, 1);

        Claim claim = Claim.requestCancellation(400L, order, key, quantities, 77L, krw(5_000), OrderCancelReason.ORDER_MISTAKE, ids::incrementAndGet, NOW, LEASE);

        assertThat(claim.type()).isEqualTo(Claim.Type.CANCELLATION);
        assertThat(claim.status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(claim.requestKey()).isEqualTo(key);
        assertThat(claim.items()).extracting(ClaimItem::id, ClaimItem::orderItemId, ClaimItem::quantity, ClaimItem::reason)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(501L, b, 1, ClaimItem.Reason.ORDER_MISTAKE));
        assertThat(ids.get()).as("0 수량 줄은 항목 아이디를 쓰지 않는다").isEqualTo(501);
        assertThat(claim.expectedRefund()).isEqualTo(krw(5_000));
        assertThat(claim.paymentId()).isEqualTo(77L);
        assertThat(claim.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-06T00:02:00.123456Z"));
        assertThat(claim.isNew()).isTrue();
        assertThat(claim.isOpenCancellation()).isTrue();
        Claim twoLines = Claim.requestCancellation(401L, order, key, Map.of(b, 1, a, 2), 77L, krw(25_000), OrderCancelReason.OTHER,
            new AtomicLong(600)::incrementAndGet, NOW, LEASE);
        assertThat(twoLines.items()).as("줄 순서로 발급하고 주문 항목 아이디 순으로 담는다").extracting(ClaimItem::id, ClaimItem::orderItemId, ClaimItem::quantity)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(601L, a, 2), org.assertj.core.groups.Tuple.tuple(602L, b, 1));
    }

    @Test
    @DisplayName("전체 취소 팩토리는 결정적 키 · 전 항목 · 전 수량으로 항목별 수량 팩토리에 위임한 것과 같다 (#684)")
    void fullCancellationDelegatesToQuantityFactory() {
        Order order = paidOrder();

        Claim full = Claim.requestCancellation(400L, order, 77L, krw(28_000), OrderCancelReason.OTHER, new AtomicLong(500)::incrementAndGet, NOW, LEASE);
        Claim viaMap = Claim.requestCancellation(400L, order, Claim.cancellationRequestKey(order.id()),
            Map.of(order.itemIds().get(0), 2, order.itemIds().get(1), 1), 77L, krw(28_000), OrderCancelReason.OTHER, new AtomicLong(500)::incrementAndGet, NOW, LEASE);

        assertThat(viaMap).isEqualTo(full);
    }

    @Test
    @DisplayName("항목별 수량 취소는 주문에 없는 항목 · 음수 · null · 줄의 주문 수량 초과 · 전부 0 · 빈 맵 · 요청 키 없음을 거부하고, 주문 수량 그대로는 받는다 (#684)")
    void partialCancellationRejectsInvalidQuantities() {
        Order order = paidOrder();
        long a = order.itemIds().get(0);
        long b = order.itemIds().get(1);
        UUID key = UUID.randomUUID();
        Function<Map<Long, Integer>, Claim> request = quantities -> Claim.requestCancellation(400L, order, key, quantities, 77L, krw(1_000),
            OrderCancelReason.OTHER, new AtomicLong(500)::incrementAndGet, NOW, LEASE);
        Map<Long, Integer> nullQuantity = new HashMap<>();
        nullQuantity.put(a, null);
        Map<Long, Integer> nullItem = new HashMap<>();
        nullItem.put(null, 1);

        assertThatThrownBy(() -> request.apply(Map.of(999L, 1))).as("주문에 없는 항목").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(Map.of(a, -1))).as("음수").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(nullQuantity)).as("수량 null").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(nullItem)).as("항목 null").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(Map.of(a, 3))).as("주문 수량 2 초과").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(Map.of(b, 2))).as("주문 수량 1 초과").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(Map.of(a, 0, b, 0))).as("전부 0").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request.apply(Map.of())).as("빈 맵").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, null, Map.of(a, 1), 77L, krw(1_000), OrderCancelReason.OTHER,
            new AtomicLong(500)::incrementAndGet, NOW, LEASE)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Claim.requestCancellation(400L, order, key, Map.of(a, 1), 77L, krw(28_001), OrderCancelReason.OTHER,
            new AtomicLong(500)::incrementAndGet, NOW, LEASE)).as("총액 초과 환불").isInstanceOf(IllegalArgumentException.class);
        assertThat(request.apply(Map.of(a, 2)).items()).extracting(ClaimItem::quantity).containsExactly(2);
    }

    @Test
    @DisplayName("결정적 전체 취소 키는 그 주문에서만 예약 키다 — 부분 취소 접수가 이 판정으로 고객 멱등 키를 거른다 (#684)")
    void reservedCancellationKey() {
        assertThat(Claim.isReservedCancellationKey(1L, Claim.cancellationRequestKey(1L))).isTrue();
        assertThat(Claim.isReservedCancellationKey(2L, Claim.cancellationRequestKey(1L))).isFalse();
        assertThat(Claim.isReservedCancellationKey(1L, UUID.randomUUID())).isFalse();
        assertThat(Claim.isReservedCancellationKey(1L, null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {Claim.REFUND_UNCONFIRMED, Claim.REFUND_BLOCKED_CODE, "PAYMENT_017", "PAYMENT_019", "PAYMENT_001", "PAYMENT_101", "X_001"})
    @DisplayName("환불 실패 분류 정본(#884)은 취소 · 반품 모두 isRefundWaiting · isRefundRejected 와 같고, 세 분류 중 정확히 하나다")
    void refundFailureKindMatchesInstancePredicates(String failureCode) {
        Claim.RefundFailureKind expected = switch (failureCode) {
            case Claim.REFUND_UNCONFIRMED -> Claim.RefundFailureKind.UNCONFIRMED;
            case Claim.REFUND_BLOCKED_CODE -> Claim.RefundFailureKind.WAITING;
            default -> Claim.RefundFailureKind.REJECTED;
        };
        for (Claim claim : List.of(requested().failRefund(failureCode), approvedReturn(true).failRefund(failureCode))) {
            assertThat(claim.status()).isEqualTo(Claim.Status.REFUND_FAILED);
            assertThat(claim.refundFailureKind()).as(claim.type().name()).isEqualTo(expected);
            assertThat(Claim.refundFailureKindOf(claim.status(), claim.failureCode())).isEqualTo(expected);
            assertThat(claim.isRefundWaiting()).isEqualTo(expected == Claim.RefundFailureKind.WAITING);
            assertThat(claim.isRefundRejected()).isEqualTo(expected == Claim.RefundFailureKind.REJECTED);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = "REFUND_FAILED", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("REFUND_FAILED 가 아니면 실패 코드가 무엇이든 환불 실패 분류는 없고 막힘 · 거절도 아니다")
    void refundFailureKindIsNullOutsideRefundFailed(Claim.Status status) {
        for (String failureCode : Arrays.asList(null, Claim.REFUND_UNCONFIRMED, Claim.REFUND_BLOCKED_CODE, Claim.RESTORATION_UNCONFIRMED, "PAYMENT_017")) {
            assertThat(Claim.refundFailureKindOf(status, failureCode)).as("%s/%s", status, failureCode).isNull();
        }
        Claim restorationFailed = requested().markRefunded(NOW).failRestoration(Claim.REFUND_BLOCKED_CODE);
        assertThat(restorationFailed.refundFailureKind()).isNull();
        assertThat(restorationFailed.isRefundWaiting()).isFalse();
        assertThat(restorationFailed.isRefundRejected()).isFalse();
    }

    private static Claim approvedReturn(boolean restock) {
        return returnRequested().approveReturn(paidOrder(), 77L, new ReturnRefundPolicy.Refund(10_000, 3_000, CurrencyCode.KRW, CUSTOMER), restock, 9, NOW, LEASE);
    }

    private static Claim returnRequested() {
        return new Claim(600, 1, UUID.fromString("00000000-0000-0000-0000-000000000600"), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(601, 11, 1, ClaimItem.Reason.CHANGE_OF_MIND)), NOW, 3L);
    }

    private static Claim returnClaim(Claim.Status status, Money refund, Long paymentId, Instant next, String failureCode, Claim.ReturnApproval approval) {
        return new Claim(600, 1, UUID.randomUUID(), Claim.Type.RETURN, status, refund, paymentId, 0, next, failureCode, null, approval,
            List.of(new ClaimItem(601, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);
    }

    private static Claim cancellation(Claim.Status status, Instant next, String failureCode, List<ClaimItem> items) {
        return new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, status, krw(1_000), 77L, 0, next, failureCode, items, NOW, 0L);
    }
}
