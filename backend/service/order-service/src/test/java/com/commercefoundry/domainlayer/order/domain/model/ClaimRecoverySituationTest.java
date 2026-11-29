package com.commercefoundry.domainlayer.order.domain.model;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 운영자 다시 시도의 도메인 규칙 (#17 A2b) — 종결 실패 다시 열기와 업무 언어 처리 상황. 테스트 값은 모두 가짜다. */
class ClaimRecoverySituationTest {
    private static final Instant NOW = Instant.parse("2026-11-10T00:00:00.123456789Z");
    private static final Claim.Decision REJECTION = new Claim.Decision("검수 불합격", 9, NOW, null);
    private static final List<ClaimItem> ITEMS = List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.OTHER));

    private static Claim cancellation(Claim.Status status, String failure, int attempts) {
        return new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, status, krw(1_000), 77L, attempts,
            Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null, failure, ITEMS, NOW, 4L);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"REFUND_FAILED, REQUESTED", "RESTORATION_FAILED, REFUNDED"})
    @DisplayName("다시 열기는 종결 실패를 그 단계의 대기 상태로 돌리고 받은 시작 횟수 · 실패 코드 없음 · 다음 시각 lease 로 둔다. 금액 · 결제 · 키는 그대로다")
    void reopenReturnsToAwaitingStepOfFailure(Claim.Status failed, Claim.Status awaiting) {
        Claim source = cancellation(failed, failed == Claim.Status.REFUND_FAILED ? Claim.REFUND_UNCONFIRMED : Claim.RESTORATION_UNCONFIRMED, 8);

        Claim reopened = source.reopen(NOW.plusSeconds(120), 3);

        assertThat(reopened.status()).isEqualTo(awaiting);
        assertThat(reopened.attemptCount()).isEqualTo(3);
        assertThat(reopened.failureCode()).isNull();
        assertThat(reopened.nextAttemptAt()).isEqualTo(Instant.parse("2026-11-10T00:02:00.123456Z"));
        assertThat(reopened.hasSameRefundRequest(source)).isTrue();
        assertThat(reopened.version()).isEqualTo(source.version());
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = {"REQUESTED", "REFUNDED", "COMPLETED"})
    @DisplayName("종결 실패가 아니면 다시 열지 않는다")
    void reopenRejectsNonFailedClaim(Claim.Status status) {
        assertThatThrownBy(() -> cancellation(status, null, 0).reopen(NOW, 0)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PAYMENT_017", "PAYMENT_019", "PAYMENT_001"})
    @DisplayName("결제사가 거절한 환불은 다시 열지 않는다 — 같은 claimId 는 늘 같은 거절이라 진짜 사유 코드만 지워진다")
    void rejectedRefundIsNotReopened(String failure) {
        Claim rejected = cancellation(Claim.Status.REFUND_FAILED, failure, 0);

        assertThat(rejected.isRefundRejected()).isTrue();
        assertThatThrownBy(() -> rejected.reopen(NOW, 0)).isInstanceOf(IllegalStateException.class);
        assertThat(cancellation(Claim.Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED, 0).isRefundRejected()).isFalse();
    }

    @Test
    @DisplayName("#684 PR-4 — 취소의 막힘(016)은 거절이 아니다 — 환불 대기(REQUESTED)로 다시 열고 처리 상황은 다른 환불 처리 대기다")
    void blockedCancellationRefundIsReopened() {
        Claim blocked = cancellation(Claim.Status.REFUND_FAILED, Claim.REFUND_BLOCKED_CODE, 0);

        assertThat(blocked.isRefundWaiting()).isTrue();
        assertThat(blocked.isRefundRejected()).isFalse();
        assertThat(blocked.reopen(NOW, 0).status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(ClaimRecoverySituation.of(blocked)).isEqualTo(ClaimRecoverySituation.REFUND_WAITING);
    }

    @Test
    @DisplayName("저장 전 클레임 · 반품은 다시 열지 않는다")
    void reopenRequiresStoredCancellation() {
        Claim unsaved = new Claim(2, 1, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, krw(1_000), 77L, 0, null, "PAYMENT_016",
            ITEMS, null, null);
        Claim returned = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);

        assertThatThrownBy(() -> unsaved.reopen(NOW, 0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> returned.reopen(NOW, 0)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest(name = "{0} · {1} → {2}")
    @CsvSource(nullValues = "null", value = {
        "REQUESTED,          null,                    AUTO_PROCESSING",
        "REFUNDED,           null,                    AUTO_PROCESSING",
        "COMPLETED,          null,                    NO_ACTION",
        "REFUND_FAILED,      REFUND_UNCONFIRMED,      REFUND_UNCONFIRMED",
        "REFUND_FAILED,      PAYMENT_016,             REFUND_WAITING",
        "REFUND_FAILED,      PAYMENT_017,             REFUND_REJECTED",
        "REFUND_FAILED,      PAYMENT_019,             REFUND_REJECTED",
        "RESTORATION_FAILED, RESTORATION_UNCONFIRMED, RESTORATION_UNCONFIRMED",
        "RESTORATION_FAILED, PRODUCT_028,             RESTORATION_REJECTED",
        "RESTORATION_FAILED, RESTORATION_DATA_INVALID, RESTORATION_REJECTED",
        "RESTORATION_FAILED, ORDER_STATUS_UNEXPECTED, ORDER_STATUS_MISMATCH"
    })
    @DisplayName("처리 상황은 상태 · 실패 코드를 운영자 언어로 옮긴다 — 원시 코드는 내지 않는다")
    void situationTranslatesStatusAndFailure(Claim.Status status, String failure, ClaimRecoverySituation expected) {
        assertThat(ClaimRecoverySituation.of(cancellation(status, failure, 0))).isEqualTo(expected);
    }

    @Test
    @DisplayName("반품 접수는 결제 후 취소 수습 대상이 아니라 조치 필요 없음이다")
    void returnHasNoRecoverySituation() {
        Claim returned = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 0L);

        assertThat(ClaimRecoverySituation.of(returned)).isEqualTo(ClaimRecoverySituation.NO_ACTION);
    }

    @Test
    @DisplayName("거절된 취소(A4 몫)와 거절된 반품은 조치 필요 없음, 승인된 반품은 자동 처리 중이다 (#17 B1 · B2b)")
    void newStatusesHaveNoRecoverySituation() {
        Claim requested = new Claim(2, 1, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.CHANGE_OF_MIND)), NOW, 0L);
        Claim approved = new Claim(2, 1, requested.requestKey(), Claim.Type.RETURN, Claim.Status.APPROVED, krw(1_000), 77L, 0, NOW, null, null,
            new Claim.ReturnApproval(ReturnRefundPolicy.Fault.CUSTOMER, false, krw(500), 9, NOW), requested.items(), NOW, 0L);

        assertThat(ClaimRecoverySituation.of(cancellation(Claim.Status.REJECTED, null, 0))).isEqualTo(ClaimRecoverySituation.NO_ACTION);
        // #17 B2b — 승인된 반품은 환불 대기(APPROVED + 다음 시각)라 취소의 REQUESTED 와 같이 자동 처리 중이다
        assertThat(ClaimRecoverySituation.of(approved)).isEqualTo(ClaimRecoverySituation.AUTO_PROCESSING);
        // 016 은 반품 · 취소 모두 막힘(다른 환불 처리 대기, 취소는 #684 PR-4 부터), 그 밖은 취소와 같은 상황이다
        assertThat(ClaimRecoverySituation.of(approved.failRefund(Claim.REFUND_BLOCKED_CODE))).isEqualTo(ClaimRecoverySituation.REFUND_WAITING);
        assertThat(ClaimRecoverySituation.of(approved.failRefund("PAYMENT_017"))).isEqualTo(ClaimRecoverySituation.REFUND_REJECTED);
        assertThat(ClaimRecoverySituation.of(approved.failRefund(Claim.REFUND_UNCONFIRMED))).isEqualTo(ClaimRecoverySituation.REFUND_UNCONFIRMED);
        assertThat(ClaimRecoverySituation.of(approved.markRefunded(NOW).failRestoration("PRODUCT_028"))).isEqualTo(ClaimRecoverySituation.RESTORATION_REJECTED);
        assertThat(ClaimRecoverySituation.of(cancellation(Claim.Status.REFUND_FAILED, "PAYMENT_016", 0))).isEqualTo(ClaimRecoverySituation.REFUND_WAITING);
        assertThat(ClaimRecoverySituation.of(cancellation(Claim.Status.REFUND_FAILED, "PAYMENT_017", 0))).isEqualTo(ClaimRecoverySituation.REFUND_REJECTED);
        assertThat(ClaimRecoverySituation.of(requested.rejectReturn(REJECTION))).isEqualTo(ClaimRecoverySituation.NO_ACTION);
    }

    @ParameterizedTest
    @EnumSource(ClaimRecoverySituation.class)
    @DisplayName("모든 처리 상황의 이름 · 설명은 원시 오류 코드를 담지 않는다")
    void situationTextHasNoRawCode(ClaimRecoverySituation situation) {
        assertThat(situation.getDisplayName() + situation.getDescription()).doesNotContainPattern("[A-Z]+_[0-9]{3}|UNCONFIRMED|UNEXPECTED");
    }
}
