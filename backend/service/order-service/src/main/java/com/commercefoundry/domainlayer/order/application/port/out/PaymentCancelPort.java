package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.shared.commerce.Money;

/**
 * payment-service 결제 취소 · 환불 실행 ({@code POST /internal/v1/payments/{paymentId}/cancellations}, {@code payment-guide.md} §8, #16 PR-2)과
 * 취소 거절 전 무환불 판정({@link #confirmNoRefund}, #17 A4) · 수동 환불 확정 전 외부 확인 환불 기록({@link #recordExternalRefund}, #693) ·
 * 대조 불가 결제의 수동 무환불 봉인({@link #confirmNoRefundManually}, #795).
 * 환불액은 order-service 의 클레임 정책이 계산하고 payment 는 실행만 한다. {@code Idempotency-Key} 는 클레임 아이디다 — 미확정이면 같은 클레임 · 같은 금액으로 다시 부른다
 * (payment 는 같은 클레임의 성공 취소를 PG 호출 없이 200 으로 돌려준다. 키 유효 기간은 14일).
 *
 * <p>트랜잭션 안에서 부르지 않는다 — PG 승인 취소 · PG 잔액 조회를 기다리는 긴 원격 호출이다.
 */
public interface PaymentCancelPort {

    /**
     * 원격 실패(4xx · 5xx · 타임아웃 · 서킷)는 예외 없이 {@link PaymentCancelQueryResult} 로 분류한다. 인자 위반은 {@link IllegalArgumentException} 이다.
     * Feign 이 아닌 {@link RuntimeException}(서비스 토큰 발급 실패 등)은 그대로 전파된다 — 호출자는 이를 UNKNOWN(나중에 같은 클레임으로 재시도)으로 다룬다.
     *
     * @param paymentId 환불할 결제 아이디 (양수)
     * @param claimId 취소 클레임 아이디 (양수) — 멱등 키
     * @param amount 환불액 (0보다 큼)
     */
    PaymentCancelQueryResult cancel(long paymentId, long claimId, Money amount);

    /**
     * 결제 후 취소 클레임의 무환불 판정 · 봉인 ({@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/void}, {@code payment-guide.md} §8-1, #17 A4).
     * 취소 거절 전에 부른다 — 결제사 거절 코드({@code PAYMENT_016 · 017 · 019})는 무환불 증거가 아니다. 결과가
     * {@link PaymentCancelVoidQueryResult.Outcome#NO_REFUND_CONFIRMED} 일 때만 거절한다. 멱등 키 헤더는 없고 경로의 클레임 아이디가 키다 —
     * 다시 부르면 payment 가 PG 잔액까지 새로 대조한 지금 판정을 준다. 어드민 동작 1회당 1회만 부르고 자동 재시도 루프에 붙이지 않는다
     * (payment 의 PG 조회가 결제 승인과 같은 서킷을 쓴다).
     *
     * <p>원격 실패(4xx · 5xx · 타임아웃 · 서킷 · 계약 위반)는 예외 없이 {@link PaymentCancelVoidQueryResult} 로 분류한다. 인자 위반은 {@link IllegalArgumentException} 이다.
     * Feign 이 아닌 {@link RuntimeException}(서비스 토큰 발급 실패 등)은 그대로 전파된다 — 호출자는 거절하지 않는다.
     *
     * @param paymentId 클레임에 저장된 결제 아이디 (양수) — 주문의 결제 기록과 같은지 부르는 쪽이 먼저 본다
     * @param orderId 클레임이 속한 주문 아이디 (양수) — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
     * @param claimId 취소 클레임 아이디 (양수)
     * @param amount 접수 때 클레임에 저장한 환불액 (0보다 큼) — 다시 계산하지 않는다
     */
    PaymentCancelVoidQueryResult confirmNoRefund(long paymentId, long orderId, long claimId, Money amount);

    /**
     * 수동 환불 확정 전 외부 확인 환불 기록 ({@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund}, {@code payment-guide.md} §8
     * "외부 확인 환불 기록 명령", #693). payment 에 먼저 기록하고 order 확정은 그 뒤에 커밋한다 — 결과가 {@link PaymentExternalRefundQueryResult#isRefundConfirmed()}
     * ({@code RECORDED} · {@code ALREADY_REFUNDED})일 때만 확정한다. {@code RECORDED} 의 경로는 원장의 정본이라 신고한 {@code channel} 과 다를 수 있다.
     * 멱등 키 헤더는 없고 경로의 클레임 아이디가 키다. 어드민 동작 1회당 1회만 부르고 자동 재시도 루프에 붙이지 않는다(payment 의 PG 조회가 결제 승인과 같은 서킷을 쓴다).
     *
     * <p><b>시간 초과는 "기록 안 됨"이 아니다</b> — 이 호출도 {@code paymentCancelClient} 의 read timeout 10초를 쓰는데, payment 의 최악 처리 시간은 약 18초다
     * (tx1 잠금 5초 + PG 잔액 조회 연결 2초 · 읽기 6초 + tx2 잠금 5초). 그래서 시간 초과로 {@code UNAVAILABLE} 이어도 payment 에는 이미 기록됐을 수 있다.
     * 같은 클레임 · 같은 금액 · 같은 주문으로 다시 부르면 PG 재조회 없이 {@code RECORDED} · {@code CLAIM_ALREADY_RECORDED} 로 수렴한다. 근거로 기록한 건(#879)은
     * 같은 근거로 부르거나 근거를 비우고 부르면 수렴하고, 환불일 · 이체 확인번호가 기록과 다르면 {@code UNCONFIRMED}({@code EVIDENCE_CONFLICT})다.
     *
     * <p>원격 실패(4xx · 5xx · 타임아웃 · 서킷 · 계약 위반)는 예외 없이 {@link PaymentExternalRefundQueryResult} 로 분류한다. 인자 위반은 {@link IllegalArgumentException}
     * · {@link NullPointerException} 이다. Feign 이 아닌 {@link RuntimeException}(서비스 토큰 발급 실패 등)은 그대로 전파된다 — 호출자는 확정하지 않는다.
     *
     * @param paymentId 클레임에 저장된 결제 아이디 (양수)
     * @param orderId 클레임이 속한 주문 아이디 (양수) — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
     * @param claimId 클레임 아이디 (양수)
     * @param amount 접수 때 클레임에 저장한 환불액 (0보다 큼) — 다시 계산하지 않는다
     * @param channel 운영자가 신고한 환불 경로
     * @param evidence 대조 불가 결제의 결제사 밖 환불 근거 (#879) — 싣지 않으면 null 이고 본문이 근거 칸이 생기기 전과 같다. 로그 · 예외 메시지에 싣지 않는다
     */
    PaymentExternalRefundQueryResult recordExternalRefund(
        long paymentId, long orderId, long claimId, Money amount, ManualRefundChannel channel, UnreconciledRefundEvidence evidence);

    /**
     * 대조 불가 결제의 '환불 없음' 수동 확정 — 운영자 근거로 무환불을 봉인한다 ({@code POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund},
     * {@code manual-no-refund-seal.md} "order 연결 계약", #795). 결과가 {@link PaymentManualNoRefundQueryResult#isConfirmed()} 일 때만 취소를 거절한다.
     * payment 는 PG 를 부르지 않고 결제 행 잠금 아래 차단 조건을 먼저 본 뒤 봉인과 최초 근거를 한 트랜잭션에 쓴다. 멱등 키 헤더는 없고 경로의 클레임 아이디가 키다 —
     * 같은 클레임의 재호출은 차단 조건을 다시 본 뒤 최초 근거(행위자 · 출처 · 메모 문자열)와 정확히 같을 때만 같은 확정으로 수렴하고, 다르면 409 {@code PAYMENT_019}
     * ({@link PaymentManualNoRefundQueryResult.UnconfirmedReason#EVIDENCE_CONFLICT})다. 어드민 동작 1회당 1회만 부르고 자동 재시도 루프에 붙이지 않는다.
     *
     * <p><b>{@code UNAVAILABLE} 은 "봉인 안 됨"이 아니다</b> — 응답 유실 · 시간 초과여도 payment 에는 이미 봉인됐을 수 있다. 수습은 같은 행위자 · 같은 메모로 다시 부르는 것이다.
     * 메모는 다듬지 않고 그대로 보낸다 — 로그 · 예외 메시지에 싣지 않는다.
     *
     * <p>원격 실패(4xx · 5xx · 타임아웃 · 서킷 · 계약 위반)는 예외 없이 {@link PaymentManualNoRefundQueryResult} 로 분류한다. 인자 위반은 {@link IllegalArgumentException}
     * · {@link NullPointerException} 이다. Feign 이 아닌 {@link RuntimeException}(서비스 토큰 발급 실패 등)은 그대로 전파된다 — 호출자는 거절하지 않는다.
     *
     * @param paymentId 클레임에 저장된 결제 아이디 (양수)
     * @param orderId 클레임이 속한 주문 아이디 (양수) — payment 가 결제의 주문과 대조한다(다르면 409 {@code PAYMENT_019})
     * @param claimId 취소 클레임 아이디 (양수)
     * @param amount 접수 때 클레임에 저장한 환불액 (0보다 큼) — 다시 계산하지 않는다
     * @param actorId 인증 · {@code SETTLEMENT_MANAGE} 인가를 마친 관리자 아이디 (양수, JWT) — 본문으로 받은 값을 쓰지 않는다
     * @param source 무환불 확인 출처
     * @param memo 운영자 확인 메모 원문 — 검증은 호출 전(요청 DTO)과 payment 의 몫이다. 여기서는 바꾸지 않는다
     */
    PaymentManualNoRefundQueryResult confirmNoRefundManually(
        long paymentId, long orderId, long claimId, Money amount, long actorId, ManualNoRefundSource source, String memo);
}
