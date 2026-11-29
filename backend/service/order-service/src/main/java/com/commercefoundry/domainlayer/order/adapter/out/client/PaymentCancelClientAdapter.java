package com.commercefoundry.domainlayer.order.adapter.out.client;

import com.commercefoundry.domainlayer.order.adapter.out.client.feign.PaymentCancelClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelVoidInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelVoidInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentExternalRefundInternalResponseSupport;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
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

    /** 멱등 키 헤더를 싣지 않는다 — 경로의 클레임 아이디가 키다. 서킷은 환불 실행 · 무환불 판정과 나뉜 {@code payment-cancellation-external-refund} 다. */
    @Override
    public PaymentExternalRefundQueryResult recordExternalRefund(long paymentId, long orderId, long claimId, Money amount, ManualRefundChannel channel) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(channel, "channel");
        if (paymentId <= 0 || orderId <= 0 || claimId <= 0 || amount.isZero()) {
            throw new IllegalArgumentException("positive paymentId, orderId, claimId and amount required");
        }
        PaymentExternalRefundInternalRequest request = new PaymentExternalRefundInternalRequest(orderId, amount.amount(), amount.currency(), wireChannel(channel));
        return paymentExternalRefundInternalResponseSupport.recordExternalRefund(paymentId, claimId,
            () -> paymentCancelClient.recordExternalRefund(paymentId, claimId, request));
    }

    /** payment 계약의 경로 문자열 — enum 이름에 기대지 않고 정확한 값을 적는다(그 밖이면 payment 가 400 {@code PAYMENT_124}). */
    private static String wireChannel(ManualRefundChannel channel) {
        return switch (channel) {
            case PG -> "PG";
            case OFF_PG -> "OFF_PG";
        };
    }
}
