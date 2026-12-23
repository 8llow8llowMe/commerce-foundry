package com.commercefoundry.apigateway.visitcountry;

import com.commercefoundry.apigateway.ratelimit.BucketRateLimiter;
import com.commercefoundry.apigateway.security.AccessTokenRevocationChecker;
import java.net.InetAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

/** 방문 국가 헤더 통합 테스트가 함께 쓰는 스텁 — Redis 없이 뜨게 하고, 실제 조회 구현을 감싸 부른 횟수를 센다 (#226). */
@TestConfiguration(proxyBeanMethods = false)
class VisitCountryTestConfig {

    /** 국가 조회를 부른 횟수. */
    static final AtomicInteger LOOKUPS = new AtomicInteger();
    /** 켜면 조회가 주소를 메시지에 담은 예외를 던진다. */
    static final AtomicBoolean FAIL_LOOKUP = new AtomicBoolean();
    /** 켜면 요청 제한기가 모든 요청을 거절한다. */
    static final AtomicBoolean DENY = new AtomicBoolean();

    static void reset() {
        LOOKUPS.set(0);
        FAIL_LOOKUP.set(false);
        DENY.set(false);
    }

    /** 실제 빈({@code visitCountryLookup})에 맡기되 횟수를 센다. */
    @Bean
    @Primary
    VisitCountryLookup countingVisitCountryLookup(@Qualifier("visitCountryLookup") VisitCountryLookup delegate) {
        return new VisitCountryLookup() {
            @Override
            public boolean usable() {
                return delegate.usable();
            }

            @Override
            public Optional<String> countryOf(InetAddress address) {
                LOOKUPS.incrementAndGet();
                if (FAIL_LOOKUP.get()) {
                    throw new IllegalStateException("lookup failed for " + address.getHostAddress());
                }
                return delegate.countryOf(address);
            }
        };
    }

    @Bean
    @Primary
    AccessTokenRevocationChecker emptyRevocationChecker() {
        return jti -> Mono.just(false);
    }

    @Bean
    @Primary
    BucketRateLimiter switchableRateLimiter() {
        return (policy, subject) -> Mono.just(!DENY.get());
    }
}
