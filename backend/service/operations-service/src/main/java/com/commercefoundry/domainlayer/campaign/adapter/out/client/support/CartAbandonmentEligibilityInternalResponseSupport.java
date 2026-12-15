package com.commercefoundry.domainlayer.campaign.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.campaign.adapter.out.client.feign.CartAbandonmentEligibilityClient;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CartAbandonmentEligibilityInternalResponseSupport {
    /** 장바구니 회차 판정 장애가 다른 order-service 관측 · 원천 조회 서킷에 섞이지 않게 나눈다. */
    static final String CIRCUIT = "order-cart-eligibility";

    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public boolean call(CartAbandonmentEligibilityClient client, long memberId, String expectedGeneration) {
        var request = new CartAbandonmentEligibilityClient.EligibilityRequest(Long.toString(memberId), expectedGeneration);
        try {
            return circuitBreakerRegistry.circuitBreaker(CIRCUIT).executeSupplier(() -> normalize(client.check(request)));
        } catch (RuntimeException exception) {
            // Feign 예외에는 응답 원문이 있을 수 있어 cause·메시지·요청 값을 전파하거나 로깅하지 않는다.
            throw unavailable();
        }
    }

    private static boolean normalize(Response<CartAbandonmentEligibilityClient.EligibilityResponse> response) {
        // 판정이 빠진 응답은 유효 · 무효 어느 쪽으로도 보지 않는다 — 발송을 보류한다
        if (response == null || response.dataHeader() == null || !response.dataHeader().success()
            || response.dataBody() == null || response.dataBody().eligible() == null) {
            throw unavailable();
        }
        return response.dataBody().eligible();
    }

    private static CampaignException unavailable() {
        return new CampaignException(CampaignErrorCode.CART_SERVICE_UNAVAILABLE);
    }
}
