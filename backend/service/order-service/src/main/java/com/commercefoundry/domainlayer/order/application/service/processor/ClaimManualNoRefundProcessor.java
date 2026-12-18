package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.global.properties.ClaimManualNoRefundProperties;
import com.commercefoundry.shared.commerce.Money;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대조 불가 결제의 '환불 없음' 수동 확정 전 payment 수동 무환불 봉인 (#795, {@code order-flow-guide.md} §5 "'환불 없음' 수동 확정",
 * {@code manual-no-refund-seal.md}) — {@link PaymentCancelPort#confirmNoRefundManually} 를 부르는 곳은 이 Processor 하나이고, 이 Processor 를 쓰는 곳은
 * 어드민 Facade 하나다({@code OrderServiceArchitectureTest}). 어드민 확정 동작 한 번에 한 번만 부르고 상세 조회 · 재시도 스케줄러 · 고객 요청은 부르지 않는다.
 *
 * <p><b>트랜잭션 밖에서만 부른다</b>({@code Propagation.NEVER}) — 원격 호출을 기다리는 동안 DB 커넥션 · 주문 잠금을 쥐지 않는다. 본문은 자격 확인(tx1)을 통과한 클레임에
 * 저장된 결제 · 주문 · 클레임 아이디 · 환불액(통화 포함)과 JWT 의 관리자 아이디, 운영자가 고른 출처, 메모 원문이다. <b>메모는 다듬지 않는다</b> — payment 가 재호출의
 * 메모 문자열을 최초 근거와 정확히 대조하기 때문이다. 메모는 로그 · 예외 메시지에 싣지 않는다.
 *
 * <p>분기는 결과의 {@code outcome} 만 본다. {@code CONFIRMED} 만 통과하고 나머지는 예외로 거절을 막는다 — {@code REFUNDED} 409 {@code ORDER_052}(일반 거절과 같다),
 * {@code UNCONFIRMED} 409 {@code ORDER_079}(안내 묶음별 문장 · 결제 쪽 봉인 여부), {@code UNAVAILABLE} · 결과 없음 · 포트 예외 503 {@code ORDER_080}.
 * 기능 플래그가 꺼져 있으면 payment 를 부르지 않고 503 {@code ORDER_081} 이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClaimManualNoRefundProcessor {

    private final PaymentCancelPort paymentCancelPort;
    private final ClaimManualNoRefundProperties properties;

    /**
     * 기능 플래그를 확인한다 — 부르는 쪽은 자격 확인(tx1) · payment 호출보다 먼저 부른다.
     *
     * @throws OrderException 꺼져 있으면 {@code NO_REFUND_CONFIRMATION_DISABLED}
     */
    public void requireEnabled() {
        if (!properties.enabled()) {
            log.warn("manual no-refund confirmation refused, feature disabled");
            throw new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_DISABLED);
        }
    }

    /**
     * payment 에 수동 무환불 봉인을 요청한다. 확정이면 그대로 돌아가고, 아니면 거절하지 않도록 예외를 던진다. 플래그를 한 번 더 본다(닫는 쪽).
     *
     * @param claim 자격 확인(tx1)을 통과한 저장된 취소 클레임 — 결제 아이디 · 환불액이 있어야 한다
     * @param actorId 인증 · {@code SETTLEMENT_MANAGE} 인가를 마친 관리자 아이디 (JWT)
     * @param source 운영자가 무환불을 확인한 출처
     * @param memo 운영자 확인 메모 원문 — 클레임 결정 사유로도 그대로 쓴다
     * @throws OrderException {@code NO_REFUND_CONFIRMATION_DISABLED} · {@code CANCELLATION_REJECTION_REFUND_FOUND} · {@code NO_REFUND_CONFIRMATION_UNVERIFIED} ·
     *     {@code NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE}
     */
    @Transactional(propagation = Propagation.NEVER)
    public void confirm(Claim claim, long actorId, ManualNoRefundSource source, String memo) {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(memo, "memo");
        requireEnabled();
        long paymentId = Objects.requireNonNull(claim.paymentId(), "paymentId");
        Money amount = Objects.requireNonNull(claim.expectedRefund(), "expectedRefund");
        PaymentManualNoRefundQueryResult result;
        try {
            result = paymentCancelPort.confirmNoRefundManually(paymentId, claim.orderId(), claim.id(), amount, actorId, source, memo);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(서비스 토큰 발급 실패 등) — 결과를 받지 못했다. 원인 메시지는 남기지 않는다(메모가 섞일 수 있다)
            log.warn("manual no-refund seal call failed. claimId={}, orderId={}, paymentId={}, error={}", claim.id(), claim.orderId(), paymentId,
                exception.getClass().getSimpleName());
            throw new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        }
        if (result == null) {
            log.error("manual no-refund seal returned no result. claimId={}, orderId={}, paymentId={}", claim.id(), claim.orderId(), paymentId);
            throw new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
        }
        // switch 식이라 Outcome 에 값이 늘면 컴파일 오류다 — 확정이 아닌 새 결과가 조용히 거절을 통과하지 않는다(닫는 쪽)
        OrderException refused = switch (result.outcome()) {
            case CONFIRMED -> null;
            case REFUNDED -> {
                // order 는 결제사 거절(환불 실패)로 알고 있는데 payment 는 이 클레임의 환불을 확정했다 — 이미 갈라진 상태다. 일반 거절과 같이 환불 완료로 확정한다
                log.warn("manual no-refund confirmation refused, payment reports refund for a refund-failed claim. records diverged. claimId={}, orderId={}, "
                    + "paymentId={}, reason={}", claim.id(), claim.orderId(), paymentId, result.reasonCode());
                yield new OrderException(OrderErrorCode.CANCELLATION_REJECTION_REFUND_FOUND);
            }
            case UNCONFIRMED -> {
                log.warn("manual no-refund confirmation refused, payment did not seal. claimId={}, orderId={}, paymentId={}, group={}, reason={}, sealed={}",
                    claim.id(), claim.orderId(), paymentId, result.unconfirmedReason(), result.reasonCode(), result.paymentSealed());
                yield new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_UNVERIFIED, guidance(result.unconfirmedReason(), result.paymentSealed()));
            }
            case UNAVAILABLE -> {
                // 봉인 안 됨이 아니다 — payment 에는 이미 봉인과 근거가 기록됐을 수 있다. 같은 대표가 같은 메모로 다시 보내면 같은 확정으로 수렴한다
                log.warn("manual no-refund confirmation refused, seal result unavailable, payment may already be sealed. claimId={}, orderId={}, paymentId={}, "
                    + "reason={}", claim.id(), claim.orderId(), paymentId, result.reasonCode());
                yield new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE);
            }
        };
        if (refused != null) {
            throw refused;
        }
        log.info("manual no-refund sealed in payment, rejection may proceed. claimId={}, orderId={}, paymentId={}, reason={}", claim.id(), claim.orderId(),
            paymentId, result.reasonCode());
    }

    /**
     * {@code ORDER_079} 의 운영자 문장 — 묶음마다 할 일을 적고, 결제 쪽 클레임 행이 환불을 거부하는 상태면(미확정이어도 {@code paymentSealed=true}) 그 사실을 덧붙인다.
     * 기술 코드는 넣지 않는다. payment 의 {@code sealed} 는 클레임 행이 {@code REJECTED}(결제사 거절) 또는 {@code VOIDED}(봉인)라는 뜻이라 수동 근거가 없는 결제사 거절
     * 취소에서도 대개 true 다 — 그래서 "'환불 없음'으로 봉인됐다"고 단정하지 않는다. 결제 쪽 기록과 다름({@code EVIDENCE_CONFLICT}, {@code PAYMENT_019})은 근거 충돌 말고도
     * 주문 · 금액 불일치에서 나므로 근거 충돌로 단정하지 않는다.
     */
    static String guidance(UnconfirmedReason reason, Boolean paymentSealed) {
        String action = switch (reason) {
            case REFUND_IN_PROGRESS -> "이 결제의 환불 처리가 아직 진행 중입니다. 잠시 뒤 같은 메모로 다시 시도해 주세요.";
            case PG_VERIFIABLE -> "이 결제는 결제사 조회로 환불 여부를 확인할 수 있는 결제입니다. 수동 확정 대신 일반 '결제 후 취소 거절'을 사용해 주세요.";
            case EVIDENCE_CONFLICT -> "결제 쪽 기록이 이 요청과 다릅니다. 처음 확정한 대표가 같은 메모로 다시 시도해도 풀리지 않으면 시스템 관리자에게 확인을 요청해 주세요.";
            case REQUEST_REJECTED -> "결제 쪽이 이 요청 값을 받지 않아 아무것도 기록되지 않았습니다. 시스템 관리자에게 확인을 요청해 주세요.";
            case PAYMENT_RECORD_ANOMALY -> "결제 기록에 확인이 필요한 상태가 있습니다. 시스템 관리자에게 확인을 요청해 주세요.";
        };
        return Boolean.TRUE.equals(paymentSealed) ? action + " 결제 쪽에 이 취소의 환불 재요청을 막는 기록(결제사 거절 또는 봉인)이 있습니다." : action;
    }
}
