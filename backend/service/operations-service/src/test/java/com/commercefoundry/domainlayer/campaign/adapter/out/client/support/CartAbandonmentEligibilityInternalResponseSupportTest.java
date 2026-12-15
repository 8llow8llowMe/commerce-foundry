package com.commercefoundry.domainlayer.campaign.adapter.out.client.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.campaign.adapter.out.client.feign.CartAbandonmentEligibilityClient;
import com.commercefoundry.domainlayer.campaign.adapter.out.client.feign.CartAbandonmentEligibilityClient.EligibilityRequest;
import com.commercefoundry.domainlayer.campaign.adapter.out.client.feign.CartAbandonmentEligibilityClient.EligibilityResponse;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** order-service 장바구니 회차 판정 응답 해석 (#230). 실제 HTTP 와 서비스 토큰은 {@code MarketingDeliveryRoundtripPostgresTest} 가 본다. */
class CartAbandonmentEligibilityInternalResponseSupportTest {

    private static final long MEMBER = 9_007_199_254_740_993L;
    private static final String GENERATION = "5f0c3a52-7b9e-4c1d-9a37-2e64d1b0c8f1";

    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final CartAbandonmentEligibilityInternalResponseSupport support = new CartAbandonmentEligibilityInternalResponseSupport(circuits);
    private final List<EligibilityRequest> requests = new ArrayList<>();

    private CartAbandonmentEligibilityClient client(Supplier<Response<EligibilityResponse>> reply) {
        return request -> {
            requests.add(request);
            return reply.get();
        };
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("판정 값을 그대로 돌려주고, 큰 회원 ID 는 십진 문자열로 보낸다")
    void returnsTheDecisionAndSendsTheMemberIdAsDecimalText(boolean eligible) {
        assertThat(support.call(client(() -> Response.success(new EligibilityResponse(eligible))), MEMBER, GENERATION)).isEqualTo(eligible);
        assertThat(requests).containsExactly(new EligibilityRequest("9007199254740993", GENERATION));
    }

    @Test
    @DisplayName("봉투 · 판정이 비거나 실패면 유효 · 무효 어느 쪽으로도 보지 않고 확인 불가다")
    void missingDecisionFailsClosed() {
        List<Supplier<Response<EligibilityResponse>>> broken = List.of(
            () -> null,
            () -> new Response<>(null, new EligibilityResponse(true)),
            () -> Response.success(null),
            () -> Response.success(new EligibilityResponse(null)));
        for (var reply : broken) {
            assertUnavailable(client(reply));
        }
        assertThat(requests).hasSize(broken.size());
    }

    @Test
    @DisplayName("원격 예외는 원문 · 원인을 싣지 않고 확인 불가로 바꾼다. 서킷이 열리면 호출하지 않는다")
    void remoteFailureDoesNotLeakAndOpenCircuitSkipsTheCall() {
        assertUnavailable(client(() -> {
            throw new IllegalStateException("private-source-body " + GENERATION);
        }));
        assertThat(requests).hasSize(1);

        circuits.circuitBreaker(CartAbandonmentEligibilityInternalResponseSupport.CIRCUIT).transitionToOpenState();
        assertUnavailable(client(() -> Response.success(new EligibilityResponse(true))));
        assertThat(requests).hasSize(1);
        assertThat(circuits.circuitBreaker("order-service").getMetrics().getNumberOfFailedCalls()).isZero();
    }

    private void assertUnavailable(CartAbandonmentEligibilityClient client) {
        assertThatThrownBy(() -> support.call(client, MEMBER, GENERATION))
            .isInstanceOfSatisfying(CampaignException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(CampaignErrorCode.CART_SERVICE_UNAVAILABLE);
                assertThat(exception.getCause()).isNull();
                assertThat(exception.getMessage()).doesNotContain("private-source-body", GENERATION);
            });
    }
}
