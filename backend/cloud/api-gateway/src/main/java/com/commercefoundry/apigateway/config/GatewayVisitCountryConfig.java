package com.commercefoundry.apigateway.config;

import com.commercefoundry.apigateway.properties.GatewayClientIpProperties;
import com.commercefoundry.apigateway.properties.GatewayVisitCountryProperties;
import com.commercefoundry.apigateway.visitcountry.DisabledVisitCountryLookup;
import com.commercefoundry.apigateway.visitcountry.MmdbVisitCountryLookup;
import com.commercefoundry.apigateway.visitcountry.VisitCountryLookup;
import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 방문 국가 판정 ({@code security-guide.md} §7-3 "하류 헤더 계약 — X-Visit-Country", #226). 필터 · 적격 판정은 {@code visitcountry} 패키지의 컴포넌트다.
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(GatewayVisitCountryProperties.class)
public class GatewayVisitCountryConfig {

    /** 꺼져 있으면(기본) 파일을 읽지 않고 스레드도 만들지 않는다. 켠 구현은 {@link AutoCloseable} 이라 컨텍스트가 닫힐 때 갱신 스레드가 끝난다. */
    @Bean
    public VisitCountryLookup visitCountryLookup(GatewayVisitCountryProperties properties, GatewayClientIpProperties clientIpProperties) {
        if (!properties.enabled()) {
            return new DisabledVisitCountryLookup();
        }
        warnIfVisitorAddressUnavailable(clientIpProperties);
        MmdbVisitCountryLookup lookup = new MmdbVisitCountryLookup(properties, Clock.systemUTC());
        lookup.start();
        return lookup;
    }

    /** 신뢰 프록시 없이는 방문자 주소를 확인할 수 없어 모든 유입이 국가 미확인이다. 켜는 순서에 따라 잠시 이럴 수 있어 기동은 막지 않는다. */
    private static void warnIfVisitorAddressUnavailable(GatewayClientIpProperties clientIpProperties) {
        if (!clientIpProperties.enabled() || clientIpProperties.trustedProxies().isEmpty()) {
            log.warn("gateway.visit-country.enabled=true but gateway.client-ip.enabled(GATEWAY_CLIENT_IP_ENABLED) is false "
                + "or gateway.client-ip.trusted-proxies(GATEWAY_TRUSTED_PROXIES) is empty. No visitor address can be verified, so every visit country stays unknown.");
        }
    }
}
