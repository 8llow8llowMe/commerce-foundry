package com.commercefoundry.domainlayer.order.adapter.out.client;

import com.commercefoundry.domainlayer.order.adapter.out.client.feign.PaymentCancelClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelVoidInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentManualNoRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelVoidInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentExternalRefundInternalResponseSupport;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.shared.commerce.Money;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentCancelClientAdapter implements PaymentCancelPort {

    private final PaymentCancelClient paymentCancelClient;
    private final PaymentCancelInternalResponseSupport paymentCancelInternalResponseSupport;
    private final PaymentCancelVoidInternalResponseSupport paymentCancelVoidInternalResponseSupport;
    private final PaymentExternalRefundInternalResponseSupport paymentExternalRefundInternalResponseSupport;

    /** {@code Idempotency-Key} 는 클레임 아이디의 10진 문자열이다 — payment 가 본문의 {@code claimId} 와 같은지 본다. */
    @Override
    public PaymentCancelQueryResult cancel(long paymentId, long claimId, Money amount) {
        Objects.requireNonNull(amount, "amount");
        if (paymentId <= 0 || claimId <= 0 || amount.isZero()) {
            throw new IllegalArgumentException("positive paymentId, claimId and amount required");
        }
        PaymentCancelInternalRequest request = new PaymentCancelInternalRequest(claimId, amount.amount(), amount.currency());
        return paymentCancelInternalResponseSupport.cancel(paymentId, claimId, amount.amount(),
            () -> paymentCancelClient.cancel(paymentId, Long.toString(claimId), request));
    }

    /** 멱등 키 헤더를 싣지 않는다 — 경로의 클레임 아이디가 키다. 서킷은 환불 실행과 나뉜 {@code payment-cancellation-void} 다. */
    @Override
    public PaymentCancelVoidQueryResult confirmNoRefund(long paymentId, long orderId, long claimId, Money amount) {
        Objects.requireNonNull(amount, "amount");
        if (paymentId <= 0 || orderId <= 0 || claimId <= 0 || amount.isZero()) {
            throw new IllegalArgumentException("positive paymentId, orderId, claimId and amount required");
        }
        PaymentCancelVoidInternalRequest request = new PaymentCancelVoidInternalRequest(orderId, amount.amount(), amount.currency());
        return paymentCancelVoidInternalResponseSupport.confirmNoRefund(paymentId, claimId,
            () -> paymentCancelClient.voidCancellation(paymentId, claimId, request));
    }

    /**
     * 멱등 키 헤더를 싣지 않는다 — 경로의 클레임 아이디가 키다. 서킷은 환불 실행 · 무환불 판정과 나뉜 {@code payment-cancellation-external-refund} 다.
     * 근거가 없으면 근거 칸을 본문에 쓰지 않는다 (#879).
     */
    @Override
    public PaymentExternalRefundQueryResult recordExternalRefund(
        long paymentId, long orderId, long claimId, Money amount, ManualRefundChannel channel, UnreconciledRefundEvidence evidence
    ) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(channel, "channel");
        if (paymentId <= 0 || orderId <= 0 || claimId <= 0 || amount.isZero()) {
            throw new IllegalArgumentException("positive paymentId, orderId, claimId and amount required");
        }
        PaymentExternalRefundInternalRequest request = evidence == null
            ? new PaymentExternalRefundInternalRequest(orderId, amount.amount(), amount.currency(), wireChannel(channel), null, null, null, null)
            : new PaymentExternalRefundInternalRequest(orderId, amount.amount(), amount.currency(), wireChannel(channel),
                evidence.actorId(), evidence.reason(), evidence.refundedOn().toString(), evidence.transferReference());
        return paymentExternalRefundInternalResponseSupport.recordExternalRefund(paymentId, claimId,
            () -> paymentCancelClient.recordExternalRefund(paymentId, claimId, request));
    }

    /**
     * 멱등 키 헤더를 싣지 않는다 — 경로의 클레임 아이디가 키다. 서킷 · 응답 봉투 · 분류 support 는 무환불 판정(void)과 같다({@code payment-cancellation-void}).
     * 메모는 다듬지 않고 그대로 싣는다 — payment 가 재호출을 최초 메모 문자열과 정확히 대조한다.
     */
    @Override
    public PaymentManualNoRefundQueryResult confirmNoRefundManually(
        long paymentId, long orderId, long claimId, Money amount, long actorId, ManualNoRefundSource source, String memo
    ) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(memo, "memo");
        if (paymentId <= 0 || orderId <= 0 || claimId <= 0 || actorId <= 0 || amount.isZero()) {
            throw new IllegalArgumentException("positive paymentId, orderId, claimId, actorId and amount required");
        }
        PaymentManualNoRefundInternalRequest request = new PaymentManualNoRefundInternalRequest(
            orderId, amount.amount(), amount.currency(), actorId, wireSource(source), memo);
        return paymentCancelVoidInternalResponseSupport.sealManualNoRefund(paymentId, claimId,
            () -> paymentCancelClient.sealManualNoRefund(paymentId, claimId, request));
    }

    /** payment 계약의 근거 출처 문자열 — enum 이름에 기대지 않고 정확한 값을 적는다(그 밖이면 payment 가 400 {@code PAYMENT_129}). */
    private static String wireSource(ManualNoRefundSource source) {
        return switch (source) {
            case PG_CONSOLE -> "PG_CONSOLE";
        };
    }

    /** payment 계약의 경로 문자열 — enum 이름에 기대지 않고 정확한 값을 적는다(그 밖이면 payment 가 400 {@code PAYMENT_124}). */
    private static String wireChannel(ManualRefundChannel channel) {
        return switch (channel) {
            case PG -> "PG";
            case OFF_PG -> "OFF_PG";
        };
    }
}
