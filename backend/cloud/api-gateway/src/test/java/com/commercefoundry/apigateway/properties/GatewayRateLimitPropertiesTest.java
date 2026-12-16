package com.commercefoundry.apigateway.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.apigateway.properties.GatewayRateLimitProperties.Limit;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GatewayRateLimitPropertiesTest {

    @ParameterizedTest
    @CsvSource({
        // 분당 횟수, 순간 허용, 초당 보충, 요청당 토큰, 버킷 크기, Retry-After
        "6,   3,  1, 10,  30, 10",
        "12,  5,  1,  5,  25,  5",
        "60,  20, 1,  1,  20,  1",
        "120, 40, 2,  1,  40,  1",
        "1,   1,  1, 60,  60, 60"
    })
    @DisplayName("분당 횟수 · 순간 허용 횟수를 토큰 버킷 값으로 바꾼다 — 60 미만은 요청 한 번에 토큰 여러 개를 쓴다")
    void translatesToTokenBucket(int perMinute, int burst, int replenish, int requested, long capacity, long retryAfter) {
        Limit limit = new Limit(perMinute, burst);

        assertThat(limit.replenishRate()).isEqualTo(replenish);
        assertThat(limit.requestedTokens()).isEqualTo(requested);
        assertThat(limit.burstCapacity()).isEqualTo(capacity);
        assertThat(limit.retryAfterSeconds()).isEqualTo(retryAfter);
    }

    @ParameterizedTest
    @CsvSource({"7, 3", "90, 3", "0, 3", "6, 0", "-1, 3"})
    @DisplayName("60 의 약수 · 배수가 아니거나 0 이하인 값은 기동에서 막는다 — 정수 토큰 버킷으로 정확히 나타낼 수 없다")
    void rejectsInvalidLimit(int perMinute, int burst) {
        assertThatThrownBy(() -> new Limit(perMinute, burst)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("yml 에 적지 않은 정책은 기본 한도를 쓴다")
    void fallsBackToDefaults() {
        GatewayRateLimitProperties properties = new GatewayRateLimitProperties(true, null, null, null, null, null);

        assertThat(properties.cartMerge()).isEqualTo(GatewayRateLimitProperties.DEFAULT_CART_MERGE);
        assertThat(properties.cartWrite()).isEqualTo(GatewayRateLimitProperties.DEFAULT_CART_WRITE);
        assertThat(properties.orderWrite()).isEqualTo(GatewayRateLimitProperties.DEFAULT_ORDER_WRITE);
        assertThat(properties.paymentWrite()).isEqualTo(new Limit(6, 3));
        assertThat(properties.orderQuote()).isEqualTo(GatewayRateLimitProperties.DEFAULT_ORDER_QUOTE);
        assertThat(properties.supportWrite()).isEqualTo(new Limit(20, 5));
        assertThat(properties.supportGuestSession()).isEqualTo(new Limit(6, 3));
        assertThat(properties.adminPageDraftWrite()).isEqualTo(new Limit(12, 5));
        assertThat(properties.adminPageImageUpload()).isEqualTo(new Limit(60, 20));
    }

    @Test
    @DisplayName("비회원 상담 자격 발급 한도는 상담 쓰기와 따로 바인딩한다 (#470)")
    void bindsSupportGuestSessionSeparately() {
        new ApplicationContextRunner().withUserConfiguration(RateLimitConfig.class)
            .withPropertyValues("gateway.rate-limit.support-guest-session.requests-per-minute=2", "gateway.rate-limit.support-guest-session.burst=1")
            .run(context -> {
                assertThat(context).hasNotFailed();
                GatewayRateLimitProperties properties = context.getBean(GatewayRateLimitProperties.class);
                assertThat(properties.supportGuestSession()).isEqualTo(new Limit(2, 1));
                assertThat(properties.supportWrite()).isEqualTo(new Limit(20, 5));
            });
    }
    @ParameterizedTest
    @CsvSource({"12, 3", "6, 4"})
    void paymentCannotExceedEitherOrderLimit(int perMinute, int burst) {
        assertThatThrownBy(() -> new GatewayRateLimitProperties(true, null, null, new Limit(6, 3), null, new Limit(perMinute, burst)))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("payment-write");
    }

    @Test
    void bindsAdminPageDraftWriteLimits() {
        new ApplicationContextRunner().withUserConfiguration(RateLimitConfig.class)
            .withPropertyValues("gateway.rate-limit.admin-page-draft-write.requests-per-minute=20", "gateway.rate-limit.admin-page-draft-write.burst=8")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(GatewayRateLimitProperties.class).adminPageDraftWrite()).isEqualTo(new Limit(20, 8));
            });
    }

    @Test
    @DisplayName("페이지 이미지 업로드 한도는 초안 쓰기와 따로 바인딩하고, 적지 않으면 분당 60회 · 순간 20회다 (#75)")
    void bindsAdminPageImageUploadSeparately() {
        ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(RateLimitConfig.class);
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(GatewayRateLimitProperties.class).adminPageImageUpload()).isEqualTo(new Limit(60, 20));
        });
        runner.withPropertyValues(
                "gateway.rate-limit.admin-page-image-upload.requests-per-minute=120", "gateway.rate-limit.admin-page-image-upload.burst=30")
            .run(context -> {
                assertThat(context).hasNotFailed();
                GatewayRateLimitProperties properties = context.getBean(GatewayRateLimitProperties.class);
                assertThat(properties.adminPageImageUpload()).isEqualTo(new Limit(120, 30));
                assertThat(properties.adminPageDraftWrite()).isEqualTo(new Limit(12, 5));
            });
    }

    @Test
    void lowerOrderLimitRequiresExplicitLowerPaymentLimit() {
        assertThatThrownBy(() -> new GatewayRateLimitProperties(true, null, null, new Limit(2, 1), null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new GatewayRateLimitProperties(true, null, null, new Limit(2, 1), null, new Limit(2, 1)).paymentWrite())
            .isEqualTo(new Limit(2, 1));
    }
    @Test
    void bindsPaymentLimitsAndRejectsUnsafeEffectiveConfigurationAtStartup() {
        ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(RateLimitConfig.class);
        runner.withPropertyValues("gateway.rate-limit.payment-write.requests-per-minute=3", "gateway.rate-limit.payment-write.burst=2")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(GatewayRateLimitProperties.class).paymentWrite()).isEqualTo(new Limit(3, 2));
            });
        runner.withPropertyValues("gateway.rate-limit.order-write.requests-per-minute=3", "gateway.rate-limit.order-write.burst=2")
            .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(GatewayRateLimitProperties.class)
    static class RateLimitConfig {
    }

}
