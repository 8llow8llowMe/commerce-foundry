package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.global.properties.ClaimUnreconciledRefundProperties;
import com.commercefoundry.shared.commerce.Money;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수동 환불 확정 전 payment 외부 확인 환불 기록 (#17 A3 · #693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령") —
 * {@link PaymentCancelPort#recordExternalRefund} 를 부르는 곳은 이 Processor 하나다. 어드민 확정 동작 한 번에 한 번만 부르고, 상세 조회 · 재시도 스케줄러 · 고객 요청은
 * 부르지 않는다(payment 의 PG 잔액 조회가 결제 승인과 같은 서킷을 쓴다).
 *
 * <p><b>트랜잭션 밖에서만 부른다</b>({@code Propagation.NEVER}) — PG 잔액 조회를 기다리는 긴 원격 호출이라 DB 커넥션 · 주문 잠금을 쥔 채 부르지 않는다.
 * 본문은 자격 확인(tx1)을 통과한 클레임에 저장된 결제 아이디 · 주문 아이디 · 클레임 아이디 · 환불액(통화 포함)이다 — 다시 계산하면 payment 가 409 {@code PAYMENT_019} 로 막는다.
 *
 * <p><b>대조 불가 결제의 근거(#879)는 플래그가 켜져 있고 · 경로가 {@code OFF_PG} 이고 · 근거를 받았을 때만 싣는다</b> — 셋 중 하나라도 아니면 본문이 근거 칸이 생기기 전과
 * 같다. order 는 결제가 대조 가능한지 모른다 — 대조 가능한 결제면 payment 가 근거를 버리고 지금처럼 PG 잔액으로 검증한다.
 *
 * <p>분기는 결과의 {@code outcome} 만 본다. 확정을 허락하는 {@code RECORDED} · {@code ALREADY_REFUNDED} 만 통과하고 나머지는 예외로 확정을 막는다 —
 * {@code UNCONFIRMED} 409 {@code ORDER_062}(안내 묶음별 운영자 문장), {@code UNAVAILABLE} · 결과 없음 · 포트 예외(서비스 토큰 발급 실패 등) 503 {@code ORDER_063}.
 * <b>응답의 경로가 정본이다</b> — {@code RECORDED} 의 경로가 신고와 다르면 응답 경로로 확정하고, {@code ALREADY_REFUNDED} 는 경로 없이 확정한다. 두 경우 모두
 * 같은 환불이 두 번 나갔을 수 있어 이중 환불 의심({@code possible double refund}) warn 을 남긴다(응답 {@code refundConfirmation} 으로도 드러난다). 이미 다른 근거로
 * 기록된 클레임({@code EVIDENCE_CONFLICT})도 두 번째 송금의 신호라 거절하면서 같은 warn 을 남긴다(#879).
 * 수동 확정의 경로는 이 Processor 의 로그에만 남는다(감사 계약은 그대로).
 * 로그에는 결제 · 클레임 아이디 · 경로 · 묶음 · 사유 코드 · 근거를 실었는지({@code evidence=present|absent})만 남긴다 — 주문번호 · 금액 · 근거 값은 남기지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClaimRefundConfirmationPaymentProcessor {

    private final PaymentCancelPort paymentCancelPort;
    private final ClaimUnreconciledRefundProperties unreconciledRefundProperties;

    /**
     * payment 에 외부 확인 환불을 기록한다. 확정해도 되면 결과를 돌려주고, 아니면 확정하지 않도록 예외를 던진다.
     *
     * @param claim 자격 확인(tx1)을 통과한 저장된 클레임 — 결제 아이디 · 환불액이 있어야 한다
     * @param requested 운영자가 신고한 환불 경로
     * @param evidence 운영자가 입력한 대조 불가 결제의 근거 — 없으면 null. 실을지는 여기서 정한다
     * @return payment 가 확정을 허락한 결과 — {@code RECORDED}(원장 경로) · {@code ALREADY_REFUNDED}
     * @throws OrderException {@code REFUND_CONFIRMATION_UNVERIFIED} · {@code REFUND_CONFIRMATION_CHECK_UNAVAILABLE}
     */
    @Transactional(propagation = Propagation.NEVER)
    public ClaimRefundConfirmationInfo recordExternalRefund(Claim claim, ManualRefundChannel requested, UnreconciledRefundEvidence evidence) {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(requested, "requested");
        long paymentId = Objects.requireNonNull(claim.paymentId(), "paymentId");
        Money amount = Objects.requireNonNull(claim.expectedRefund(), "expectedRefund");
        boolean enabled = unreconciledRefundProperties.enabled();
        UnreconciledRefundEvidence sent = enabled && requested == ManualRefundChannel.OFF_PG ? evidence : null;
        String evidenceLabel = sent == null ? "absent" : "present";
        PaymentExternalRefundQueryResult result;
        try {
            result = paymentCancelPort.recordExternalRefund(paymentId, claim.orderId(), claim.id(), amount, requested, sent);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(서비스 토큰 발급 실패 등) — 판정을 받지 못했다. 원인 메시지는 남기지 않는다(근거가 섞일 수 있다)
            log.warn("refund confirmation payment record call failed. claimId={}, paymentId={}, error={}", claim.id(), paymentId,
                exception.getClass().getSimpleName());
            throw new OrderException(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        }
        if (result == null) {
            log.error("refund confirmation payment record returned no result. claimId={}, paymentId={}", claim.id(), paymentId);
            throw new OrderException(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        }
        // switch 식이라 Outcome 에 값이 늘면 컴파일 오류다 — 확정이 아닌 새 결과가 조용히 확정을 통과하지 않는다(닫는 쪽)
        return switch (result.outcome()) {
            case RECORDED -> recorded(claim.id(), paymentId, requested, result);
            case ALREADY_REFUNDED -> alreadyRefunded(claim.id(), paymentId, requested, result);
            case UNCONFIRMED -> {
                String cause = result.unconfirmedReason() == UnconfirmedReason.EVIDENCE_CONFLICT
                    ? "possible double refund, payment already recorded different evidence" : "refused, payment did not record external refund";
                log.warn("refund confirmation {}. claimId={}, paymentId={}, requested={}, group={}, reason={}, evidence={}", cause, claim.id(), paymentId,
                    requested, result.unconfirmedReason(), result.reasonCode(), evidenceLabel);
                throw new OrderException(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED, guidance(result.unconfirmedReason(), enabled && sent == null));
            }
            case UNAVAILABLE -> {
                log.warn("refund confirmation refused, payment record unavailable. claimId={}, paymentId={}, requested={}, reason={}, evidence={}", claim.id(),
                    paymentId, requested, result.reasonCode(), evidenceLabel);
                throw new OrderException(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
            }
        };
    }

    private static ClaimRefundConfirmationInfo recorded(long claimId, long paymentId, ManualRefundChannel requested, PaymentExternalRefundQueryResult result) {
        ManualRefundChannel ledger = result.channel();
        if (ledger != requested) {
            // 이미 기록된 클레임이면 payment 는 신고가 아니라 기록된 경로로 답한다 — 원장이 정본이라 그 경로로 확정한다. 앞서 다른 경로로 환불을 신고 · 기록했는데
            // 이번에 또 다른 경로로 환불했다고 신고한 것이라, 같은 환불이 두 번 나갔을 수 있다(이중 환불 의심으로 같이 분류한다)
            log.warn("refund confirmation possible double refund, payment ledger channel differs from reported channel, ledger channel wins. claimId={}, "
                + "paymentId={}, requested={}, recorded={}, reason={}", claimId, paymentId, requested, ledger, result.reasonCode());
        } else {
            log.info("refund confirmation recorded in payment. claimId={}, paymentId={}, channel={}, reason={}, pgReconciled={}", claimId, paymentId, ledger,
                result.reasonCode(), result.pgReconciled());
        }
        return ClaimRefundConfirmationInfo.recorded(ledger, result.pgReconciled());
    }

    /**
     * 우리 PG 취소가 이미 성공해 있었다 — 운영자는 그 사이 결제사 관리자 화면에서 또 취소했거나 계좌 송금으로 또 돌려줬을 수 있어 신고 경로와 무관하게 이중 환불 의심
     * warn 이다(확정은 막지 않는다 — 환불은 확정이다).
     */
    private static ClaimRefundConfirmationInfo alreadyRefunded(long claimId, long paymentId, ManualRefundChannel requested,
        PaymentExternalRefundQueryResult result) {
        log.warn("refund confirmation possible double refund, PG cancel already succeeded before admin confirmation. claimId={}, paymentId={}, requested={}, "
            + "reason={}", claimId, paymentId, requested, result.reasonCode());
        return ClaimRefundConfirmationInfo.alreadyRefunded();
    }

    /**
     * {@code ORDER_062} 의 운영자 문장 — 묶음마다 할 일을 적는다. 기술 코드는 넣지 않는다. 대기 문구에 시간을 적지 않는 것은 확정 버튼이 기한 기준 + 14일 − lease 에
     * 열리는데 payment 는 이 클레임의 결제 취소가 처음 만들어진 때(재시도 백오프로 접수보다 늦을 수 있다) + 14일 + 여유 뒤에 기록해 남은 시간이 건마다 다르기 때문이다.
     *
     * @param evidenceAcceptable 근거를 입력해 다시 확정할 수 있는가 (#879) — 플래그가 켜져 있고 이번 요청에 근거를 싣지 않았을 때다. 근거를 실었는데도 대조 불가라는 답이면
     *     (근거를 모르는 이전 payment) 같은 입력을 다시 권하지 않는다
     */
    static String guidance(UnconfirmedReason reason, boolean evidenceAcceptable) {
        return switch (reason) {
            case WAITING -> "결제 쪽 환불 확인 대기 기간이 아직 끝나지 않았습니다. 대기 기간이 끝난 뒤 다시 시도해 주세요.";
            case OTHER_REFUND_IN_PROGRESS -> "같은 결제의 다른 환불이 아직 끝나지 않았습니다. 잠시 뒤 다시 시도하고, 계속되면 그 환불을 먼저 마무리해 주세요.";
            case CHANNEL_MISMATCH -> "고른 환불 방법으로는 결제사 잔액이 맞지 않습니다. 결제사 관리자 화면에서 환불 방법과 금액을 다시 확인해 주세요.";
            case SEALED -> "이 취소는 이미 '환불 없음'으로 확인돼 계좌 송금 등 결제사 밖 환불로는 남길 수 없습니다. 결제사 관리자 화면에서 환불했다면 그 방법으로 다시 시도해 "
                + "주세요. 계속 막히면 시스템 관리자에게 문의해 주세요.";
            case PAYMENT_RECORD_ANOMALY -> "결제 기록이 이 환불과 맞지 않습니다. 시스템 관리자에게 확인을 요청해 주세요.";
            case UNVERIFIABLE -> evidenceAcceptable
                ? "이 결제는 결제사 잔액으로 환불을 확인할 수 없는 결제(가상계좌 · 해외 통화 등)입니다. 결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인하고, "
                    + "이미 환불돼 있으면 시스템 관리자에게 문의해 주세요. 계좌 송금 등으로 환불했다면 환불 방법을 '결제사 밖 환불'로 고르고 환불일과 이체 확인번호를 함께 입력해 "
                    + "다시 시도해 주세요. 계좌번호 · 고객 정보는 입력하지 마세요."
                : "이 결제는 결제사 잔액으로 환불을 확인할 수 없는 결제(가상계좌 · 해외 통화 등)라 지금은 환불 완료로 확정할 수 없습니다. 시스템 관리자에게 문의해 주세요.";
            // 처음 기록과 다른 송금일 수 있다 — 두 칸을 비우면 그대로 확정되므로 이중 환불 확인을 먼저 안내한다
            case EVIDENCE_CONFLICT -> "이번에 따로 송금했다면 이중 환불인지 먼저 확인해 주세요. 이 환불은 이미 다른 환불일이나 이체 확인번호로 결제 기록에 남아 있습니다. "
                + "송금이 한 번뿐이었다면 처음 입력한 값으로, 또는 환불일과 이체 확인번호를 모두 비우고 다시 시도해 주세요.";
            case EVIDENCE_DATE_INVALID -> "환불일이 결제 승인일보다 빠르거나 오늘보다 늦습니다. 실제로 환불한 날짜를 확인해 다시 입력해 주세요.";
        };
    }
}
