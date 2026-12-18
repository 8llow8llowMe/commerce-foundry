package com.commercefoundry.domainlayer.order.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelVoidInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelVoidInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalRequest;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentManualNoRefundInternalRequest;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * payment-service internal 결제 취소 (#16 PR-2, {@code payment-guide.md} §8)와 무환불 판정(#17 A4, §8-1) · 외부 확인 환불 기록(#693, §8) · 수동 무환불 봉인(#795).
 * 서비스 토큰을 싣는다
 * ({@link InternalFeignClientConfiguration}, {@code aud=payment-service}). 결제 조회({@link PaymentClient})와 대상이 같아 {@code contextId} 로 나눈다 —
 * PG 취소 · PG 잔액 조회를 기다리므로 read timeout 을 {@code spring.cloud.openfeign.client.config.paymentCancelClient} 로 따로 길게 둔다.
 *
 * <p>직접 부르지 않는다 — 서킷 · 결과 분류는 {@code PaymentCancelInternalResponseSupport} · {@code PaymentCancelVoidInternalResponseSupport} ·
 * {@code PaymentExternalRefundInternalResponseSupport} 가 감싸고, application 에는 {@code PaymentCancelPort} 로만 나간다.
 */
@FeignClient(
    name = "${feign-client.target-services.payment-service:payment-service}",
    contextId = "paymentCancelClient",
    configuration = InternalFeignClientConfiguration.class)
public interface PaymentCancelClient {

    /** 같은 클레임의 성공 취소가 있으면 PG 호출 없이 200 이다. 거절은 4xx 봉투의 {@code resultCode}({@code PAYMENT_*}), 미확정은 503 {@code PAYMENT_018}. */
    @PostMapping("/internal/v1/payments/{paymentId}/cancellations")
    Response<PaymentCancelInternalResponse> cancel(
        @PathVariable("paymentId") long paymentId, @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody PaymentCancelInternalRequest request);

    /**
     * 무환불 판정 · 봉인. 판정은 200 데이터({@code outcome})다. 멱등 키 헤더가 없다 — 경로의 claimId 가 키이고, 다시 부르면 payment 가 PG 잔액까지 새로 대조한다.
     * 오류는 4xx 봉투의 {@code resultCode}({@code PAYMENT_001} · {@code 017} · {@code 019} · {@code 012}, 검증 {@code PAYMENT_1xx}).
     */
    @PostMapping("/internal/v1/payments/{paymentId}/cancellations/{claimId}/void")
    Response<PaymentCancelVoidInternalResponse> voidCancellation(
        @PathVariable("paymentId") long paymentId, @PathVariable("claimId") long claimId, @RequestBody PaymentCancelVoidInternalRequest request);

    /**
     * 외부 확인 환불 기록. 판정은 200 데이터({@code outcome} · {@code reason} · {@code channel})다. 멱등 키 헤더가 없다 — 경로의 claimId 가 키이고,
     * 이미 기록된 클레임이면 payment 가 PG 를 다시 조회하지 않고 기록된 경로로 답한다.
     * 오류는 4xx 봉투의 {@code resultCode}({@code PAYMENT_001} · {@code 017} · {@code 019} · {@code 012}, 검증 {@code PAYMENT_1xx}).
     */
    @PostMapping("/internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund")
    Response<PaymentExternalRefundInternalResponse> recordExternalRefund(
        @PathVariable("paymentId") long paymentId, @PathVariable("claimId") long claimId, @RequestBody PaymentExternalRefundInternalRequest request);

    /**
     * 대조 불가 결제의 수동 무환불 봉인(#795). 판정은 200 데이터로 void 와 같은 봉투다 — 확정은 {@code NO_REFUND_CONFIRMED} · 이유 {@code MANUAL_CONFIRMATION}.
     * 멱등 키 헤더가 없다 — 경로의 claimId 가 키이고, 재호출은 최초 근거(행위자 · 출처 · 메모)와 같을 때만 같은 확정이다. PG 를 부르지 않는다.
     * 오류는 4xx 봉투의 {@code resultCode}({@code PAYMENT_001} · {@code 017} · {@code 019} · {@code 012}, 검증 {@code PAYMENT_1xx} · 근거 {@code 128} ~ {@code 130}).
     */
    @PostMapping("/internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund")
    Response<PaymentCancelVoidInternalResponse> sealManualNoRefund(
        @PathVariable("paymentId") long paymentId, @PathVariable("claimId") long claimId, @RequestBody PaymentManualNoRefundInternalRequest request);
}
