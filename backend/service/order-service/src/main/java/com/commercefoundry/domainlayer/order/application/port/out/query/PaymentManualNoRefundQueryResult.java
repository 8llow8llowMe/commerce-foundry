package com.commercefoundry.domainlayer.order.application.port.out.query;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * payment-service 수동 무환불 봉인 호출 결과 (#795, {@code manual-no-refund-seal.md} "order 연결 계약") — 원격 응답 · 예외를 이 값으로만 바꿔 내보낸다
 * (원격 본문 · cause · 메모를 싣지 않는다). <b>취소 거절을 허락하는 값은 {@link Outcome#CONFIRMED} 하나다</b>({@link #isConfirmed()}) — 나머지는 모두 거절을 막는 닫힌 쪽이다.
 *
 * <ul>
 *   <li>{@link Outcome#CONFIRMED} — payment 가 운영자 근거로 이 클레임을 무환불로 봉인했다(이번에 기록했거나 같은 근거로 이미 기록됨). 성공 봉투 · 같은 결제 · 같은 클레임 ·
 *       {@code NO_REFUND_CONFIRMED} · {@code sealed=true} · 이유 {@code MANUAL_CONFIRMATION} 일 때만</li>
 *   <li>{@link Outcome#REFUNDED} — 이 클레임으로 환불이 확정됐다(우리 PG 취소 또는 외부 확인 환불). 거절하면 안 된다</li>
 *   <li>{@link Outcome#UNCONFIRMED} — payment 가 지금은 봉인하지 못한다고 답했거나 {@code PAYMENT_*} 4xx 로 답했다. 안내 묶음은 {@code unconfirmedReason}</li>
 *   <li>{@link Outcome#UNAVAILABLE} — 결과를 받지 못했다: 전송 실패 · 타임아웃 · 5xx · 서킷 열림 · 코드 없는 4xx · 계약 위반. payment 에는 이미 봉인됐을 수 있다</li>
 * </ul>
 *
 * @param unconfirmedReason 운영자 안내 묶음 — {@link Outcome#UNCONFIRMED} 에만 있고 그 밖은 null 이다
 * @param reasonCode 로그용 사유 코드 — payment 판정 이유({@code MANUAL_CONFIRMATION} 등) · 오류 봉투의 resultCode · 어댑터의 분류 코드({@code CIRCUIT_OPEN} 등).
 *     영문 대문자로 시작하는 대문자 · 숫자 · 밑줄 40자 이하만 받는다 — 원격 임의 문자열을 그대로 싣지 않는다
 * @param paymentSealed payment 판정 봉투의 {@code sealed} — 이 클레임의 결제 쪽 봉인이 이미 있는가. {@link Outcome#CONFIRMED} 는 항상 true,
 *     200 {@link Outcome#UNCONFIRMED} 는 응답 값 그대로(없으면 null), 4xx 미확정 · {@link Outcome#REFUNDED} · {@link Outcome#UNAVAILABLE} 는 null 이다.
 *     미확정이어도 true 면 결제 쪽은 이미 봉인돼 되돌릴 수 없다 — 운영자 안내용이고 거절 허락 판단에는 쓰지 않는다
 */
public record PaymentManualNoRefundQueryResult(Outcome outcome, UnconfirmedReason unconfirmedReason, String reasonCode, Boolean paymentSealed) {

    private static final Pattern REASON_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");

    public PaymentManualNoRefundQueryResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (!REASON_CODE.matcher(reasonCode).matches()) {
            throw new IllegalArgumentException("reasonCode must be 1~40 upper-case letters, digits or underscores");
        }
        if ((outcome == Outcome.UNCONFIRMED) != (unconfirmedReason != null)) {
            throw new IllegalArgumentException("unconfirmedReason is present only for UNCONFIRMED: " + outcome);
        }
        boolean sealedAllowed = switch (outcome) {
            case CONFIRMED -> Boolean.TRUE.equals(paymentSealed);
            case UNCONFIRMED -> true;
            case REFUNDED, UNAVAILABLE -> paymentSealed == null;
        };
        if (!sealedAllowed) {
            throw new IllegalArgumentException("paymentSealed must be true for CONFIRMED and null for REFUNDED or UNAVAILABLE: " + outcome);
        }
    }

    public static PaymentManualNoRefundQueryResult confirmed(String reasonCode) {
        return new PaymentManualNoRefundQueryResult(Outcome.CONFIRMED, null, reasonCode, Boolean.TRUE);
    }

    public static PaymentManualNoRefundQueryResult refunded(String reasonCode) {
        return new PaymentManualNoRefundQueryResult(Outcome.REFUNDED, null, reasonCode, null);
    }

    /** payment 가 봉인 여부를 답하지 않은 미확정 — {@code PAYMENT_*} 4xx 다. {@code paymentSealed} 는 null 이다. */
    public static PaymentManualNoRefundQueryResult unconfirmed(UnconfirmedReason unconfirmedReason, String reasonCode) {
        return unconfirmed(unconfirmedReason, reasonCode, null);
    }

    /** 200 {@code UNCONFIRMED} 판정 — {@code paymentSealed} 는 응답의 {@code sealed} 그대로다(없으면 null). */
    public static PaymentManualNoRefundQueryResult unconfirmed(UnconfirmedReason unconfirmedReason, String reasonCode, Boolean paymentSealed) {
        return new PaymentManualNoRefundQueryResult(Outcome.UNCONFIRMED, unconfirmedReason, reasonCode, paymentSealed);
    }

    public static PaymentManualNoRefundQueryResult unavailable(String reasonCode) {
        return new PaymentManualNoRefundQueryResult(Outcome.UNAVAILABLE, null, reasonCode, null);
    }

    /** 사유 코드 모양인가 — 원격 판정 이유를 이 값에 실을지 어댑터가 먼저 본다. 생성자와 같은 식이라 true 인 값은 생성자에서 예외가 나지 않는다. */
    public static boolean isReasonCode(String value) {
        return value != null && REASON_CODE.matcher(value).matches();
    }

    /** 취소 거절을 허락하는가 — {@link Outcome#CONFIRMED} 일 때만 true 다. */
    public boolean isConfirmed() {
        return outcome == Outcome.CONFIRMED;
    }

    public enum Outcome {
        /** 수동 무환불 봉인 확정 — 취소를 거절해도 된다. */
        CONFIRMED,
        /** 이 클레임으로 환불이 확정됐다 — 거절하지 않는다. */
        REFUNDED,
        /** payment 가 지금은 봉인하지 못했다 — 거절하지 않는다. 묶음별 안내대로 해소한 뒤 다시 부른다. */
        UNCONFIRMED,
        /** 결과를 받지 못했다 — 거절하지 않는다. payment 에는 봉인됐을 수 있으니 같은 근거(같은 행위자 · 같은 메모)로 다시 부른다. */
        UNAVAILABLE
    }

    /**
     * 미확정 사유의 운영자 안내 묶음 — payment 판정 이유 · 오류 코드를 운영자가 할 일 단위로 묶는다. 안내 문구는 호출하는 흐름이 정한다.
     * 묶음 표는 어댑터의 응답 support({@code PaymentCancelVoidInternalResponseSupport}) 한 곳에 있다.
     */
    public enum UnconfirmedReason {
        /** 환불 진행 중 — 이 클레임 · 같은 결제의 다른 클레임 취소가 끝나지 않았거나 거절을 정착하는 중이거나 요청이 겹쳤다({@code PAYMENT_012}). 잠시 뒤 다시 확정한다. */
        REFUND_IN_PROGRESS,
        /** PG 대조 가능 — 결제사 잔액으로 자동 대조할 수 있는 결제다. 수동 확정이 아니라 일반 취소 거절을 쓴다. */
        PG_VERIFIABLE,
        /**
         * 근거 충돌 — payment 가 409 {@code PAYMENT_019} 로 거절했다. 이 클레임에 다른 행위자 · 출처 · 메모의 근거가 이미 기록됐을 수 있다(그 밖에 주문 · 금액이 결제 기록과
         * 다를 때도 같은 코드다). 처음 확정한 대표가 같은 메모로 다시 요청한다.
         */
        EVIDENCE_CONFLICT,
        /**
         * 요청 거절 — payment 가 400 검증 코드({@code PAYMENT_100} · 필드별 {@code PAYMENT_1xx}, 근거 칸 {@code 128}~{@code 130} 포함)로 요청 값을 거절했다.
         * 아무것도 기록되지 않았다. 같은 값으로 다시 보내면 같은 결과다 — 입력(메모 등)을 고치거나, order 검증과 어긋난 것이면 개발자가 확인한다.
         */
        REQUEST_REJECTED,
        /**
         * 결제 기록 이상 — 원장 불일치 · 남은 금액 부족 · 자동 취소 미해결 · 상태 미지원이거나 payment 가 검증 밖의 {@code PAYMENT_*} 4xx({@code 001} · {@code 017} 등)로
         * 거절했거나 모르는 · 없는 사유다. 개발자가 확인한다.
         */
        PAYMENT_RECORD_ANOMALY
    }
}
