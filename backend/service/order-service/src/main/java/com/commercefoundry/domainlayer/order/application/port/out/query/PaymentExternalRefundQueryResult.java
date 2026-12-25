package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * payment-service 외부 확인 환불 기록 호출 결과 (#693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령") — 원격 응답 · 예외를 이 값으로만 바꿔 내보낸다
 * (원격 본문 · cause 를 싣지 않는다). <b>수동 환불 확정을 허락하는 값은 {@link Outcome#RECORDED} · {@link Outcome#ALREADY_REFUNDED} 둘이다</b>
 * ({@link #isRefundConfirmed()}) — 나머지는 모두 확정을 막는 닫힌 쪽이다.
 *
 * <ul>
 *   <li>{@link Outcome#RECORDED} — 이 클레임의 환불이 외부 확인 환불로 payment 원장에 있다(이번에 기록했거나 이미 기록됨). {@code channel} 은 원장에 기록된 경로다</li>
 *   <li>{@link Outcome#ALREADY_REFUNDED} — 이 클레임의 우리 PG 취소가 이미 성공했다. 외부 기록은 쓰지 않았고 {@code channel} 은 null 이다</li>
 *   <li>{@link Outcome#UNCONFIRMED} — payment 가 지금은 기록하지 못한다고 답했거나(PG 장애 밖의 사유) {@code PAYMENT_*} 4xx 로 답했다. 안내 묶음은 {@code unconfirmedReason}</li>
 *   <li>{@link Outcome#UNAVAILABLE} — 판정을 받지 못했다: PG 조회 장애({@code PG_UNAVAILABLE}) · 전송 실패 · 타임아웃 · 5xx · 서킷 열림 · 코드 없는 4xx · 계약 위반</li>
 * </ul>
 *
 * @param channel 원장에 기록된 환불 경로 — {@link Outcome#RECORDED} 에만 있고 그 밖은 null 이다. 신고한 경로와 다를 수 있다(이미 기록된 클레임이면 기록된 경로)
 * @param pgReconciled 결제사 잔액으로 대조한 기록인가 (#879) — false 는 운영자 근거만으로 남긴 결제사 밖 환불이다. {@link Outcome#RECORDED} 에만 있고, 이 값을 주지 않는
 *     이전 payment 면 null(모름)이다
 * @param unconfirmedReason 운영자 안내 묶음 — {@link Outcome#UNCONFIRMED} 에만 있고 그 밖은 null 이다
 * @param reasonCode 로그용 사유 코드 — payment 판정 이유({@code PG_VERIFIED} 등) · 오류 봉투의 resultCode · 어댑터의 분류 코드({@code CIRCUIT_OPEN} 등).
 *     영문 대문자로 시작하는 대문자 · 숫자 · 밑줄 40자 이하만 받는다 — 원격 임의 문자열을 그대로 싣지 않는다
 */
public record PaymentExternalRefundQueryResult(
    Outcome outcome, ManualRefundChannel channel, Boolean pgReconciled, UnconfirmedReason unconfirmedReason, String reasonCode
) {

    private static final Pattern REASON_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");

    public PaymentExternalRefundQueryResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (!REASON_CODE.matcher(reasonCode).matches()) {
            throw new IllegalArgumentException("reasonCode must be 1~40 upper-case letters, digits or underscores");
        }
        if ((outcome == Outcome.RECORDED) != (channel != null)) {
            throw new IllegalArgumentException("channel is present only for RECORDED: " + outcome);
        }
        if (pgReconciled != null && outcome != Outcome.RECORDED) {
            throw new IllegalArgumentException("pgReconciled is present only for RECORDED: " + outcome);
        }
        if (Boolean.FALSE.equals(pgReconciled) && channel != ManualRefundChannel.OFF_PG) {
            throw new IllegalArgumentException("unreconciled record must be OFF_PG: " + channel);
        }
        if ((outcome == Outcome.UNCONFIRMED) != (unconfirmedReason != null)) {
            throw new IllegalArgumentException("unconfirmedReason is present only for UNCONFIRMED: " + outcome);
        }
    }

    public static PaymentExternalRefundQueryResult recorded(ManualRefundChannel channel, Boolean pgReconciled, String reasonCode) {
        return new PaymentExternalRefundQueryResult(Outcome.RECORDED, channel, pgReconciled, null, reasonCode);
    }

    public static PaymentExternalRefundQueryResult alreadyRefunded(String reasonCode) {
        return new PaymentExternalRefundQueryResult(Outcome.ALREADY_REFUNDED, null, null, null, reasonCode);
    }

    public static PaymentExternalRefundQueryResult unconfirmed(UnconfirmedReason unconfirmedReason, String reasonCode) {
        return new PaymentExternalRefundQueryResult(Outcome.UNCONFIRMED, null, null, unconfirmedReason, reasonCode);
    }

    public static PaymentExternalRefundQueryResult unavailable(String reasonCode) {
        return new PaymentExternalRefundQueryResult(Outcome.UNAVAILABLE, null, null, null, reasonCode);
    }

    /** 사유 코드 모양인가 — 원격 판정 이유를 이 값에 실을지 어댑터가 먼저 본다. */
    public static boolean isReasonCode(String value) {
        return value != null && REASON_CODE.matcher(value).matches();
    }

    /** 수동 환불 확정을 허락하는가 — {@link Outcome#RECORDED} · {@link Outcome#ALREADY_REFUNDED} 일 때만 true 다. */
    public boolean isRefundConfirmed() {
        return outcome == Outcome.RECORDED || outcome == Outcome.ALREADY_REFUNDED;
    }

    public enum Outcome {
        /** 외부 확인 환불로 원장에 있다 — 수동 환불을 확정해도 된다. 확정은 {@code channel}(원장의 경로)로 기록한다. */
        RECORDED,
        /** 우리 PG 취소가 이미 성공했다 — 환불은 확정이다. */
        ALREADY_REFUNDED,
        /** payment 가 지금은 기록하지 못했다 — 확정하지 않는다. 사유를 해소한 뒤 다시 부른다. */
        UNCONFIRMED,
        /** 판정을 받지 못했다 — 확정하지 않고, 나중에 다시 부를 수 있다. */
        UNAVAILABLE
    }

    /**
     * 미확정 사유의 운영자 안내 묶음 — payment 판정 이유를 운영자가 할 일 단위로 묶는다. 안내 문구는 호출하는 흐름이 정한다.
     * 묶음 표는 어댑터의 응답 support({@code PaymentExternalRefundInternalResponseSupport}) 한 곳에 있다.
     */
    public enum UnconfirmedReason {
        /** 대기 중 — 이 클레임의 PG 취소가 아직 진행 중일 수 있거나 결제사 거절을 기록한 지 얼마 안 됐다. 시간이 지난 뒤 다시 확정한다. */
        WAITING,
        /** 다른 환불 진행 중 — 같은 결제의 다른 취소가 끝나지 않았거나 판정 사이에 결제 원장이 바뀌었거나 요청이 겹쳤다({@code PAYMENT_012}). 잠시 뒤 다시 확정한다. */
        OTHER_REFUND_IN_PROGRESS,
        /** 환불 방법 불일치 — PG 잔액이 신고한 환불 경로로 설명되지 않는다. 환불 경로 · 금액을 PG 상점관리자와 대조한다. */
        CHANNEL_MISMATCH,
        /** 봉인 — 이 클레임은 무환불로 봉인돼 PG 밖 환불로는 기록할 수 없다(PG 증거로만 바꿀 수 있다). */
        SEALED,
        /** 결제 기록 이상 — 결제 상태 · 남은 금액 · 클레임 기록이 기록 조건에 맞지 않거나 payment 가 요청을 거절했다({@code PAYMENT_012} 밖의 {@code PAYMENT_*} 4xx · 모르는 사유). */
        PAYMENT_RECORD_ANOMALY,
        /** 대조 불가 — PG 잔액으로 검증할 수 없는 결제다(가상계좌 · KRW 외 · 결제키 없음). 결제사 밖 환불이면 근거(환불일 · 이체 확인번호)로 확정한다 (#879). */
        UNVERIFIABLE,
        /** 근거 불일치 — 이 클레임은 이미 다른 환불일 · 이체 확인번호로 기록돼 있다 (#879). 처음 값으로, 또는 근거를 비우고 다시 확정한다. */
        EVIDENCE_CONFLICT,
        /** 환불일 범위 밖 — 환불일이 결제 승인일보다 이르거나 미래다 (#879). 날짜를 고쳐 다시 확정한다. */
        EVIDENCE_DATE_INVALID
    }
}
