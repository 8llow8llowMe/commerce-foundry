package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.ratelimit.UpstreamHeaderRecorder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * 끈 기본값({@code gateway.visit-country.enabled=false})에서 {@code X-Visit-Country} 를 싣지 않고, 외부가 보낸 같은 이름 헤더는 그래도 지우는지 본다 (#226).
 * 수집 API 는 필수 보호라 {@code client-ip} 는 켜 둔다 — 신뢰 프록시 뒤의 적격 유입이어도 헤더가 없어야 한다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = {
    GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY, "gateway.client-ip.trusted-proxies=127.0.0.1"
})
@Import(VisitCountryTestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitCountryHeaderDisabledTest {

    private static final UpstreamHeaderRecorder UPSTREAM = new UpstreamHeaderRecorder();

    @Autowired
    @Qualifier("visitCountryLookup")
    private VisitCountryLookup lookup;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void registerServiceInstances(DynamicPropertyRegistry registry) {
        UPSTREAM.register(registry);
        UPSTREAM.registerService(registry, "operations-service");
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @BeforeEach
    void reset() {
        UPSTREAM.clear();
        VisitCountryTestConfig.reset();
    }

    @Test
    @DisplayName("수집 라우트: 적격 유입이어도 싣지 않고, 외부가 보낸 값은 대소문자 · 개수와 무관하게 지운다")
    void forgedHeadersAreRemovedOnAnalyticsRoute() {
        byte[] body = VisitCountryHeaderTest.LANDING.getBytes(StandardCharsets.UTF_8);

        String status = UpstreamHeaderRecorder.raw(port, "POST", VisitCountryHeaderTest.EVENTS, List.of(
            "x-visit-country: ZW", "X-VISIT-COUNTRY: ZM", "X-Visit-Country: ZA", "X-Visit-Country: YE",
            "X-Forwarded-For: " + VisitCountryHeaderTest.VISITOR, "Content-Type: application/json", "Content-Length: " + body.length), body);

        assertThat(status).contains(" 200 ");
        assertThat(UPSTREAM.onlyRequestHeader(VisitCountryHeaderFilter.HEADER)).isEmpty();
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(body);
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @Test
    @DisplayName("일반 라우트에서도 지운다")
    void forgedHeadersAreRemovedOnOtherRoute() {
        String status = UpstreamHeaderRecorder.rawGet(port, "/api/v1/products/1", List.of(
            "x-visit-country: ZW", "X-VISIT-COUNTRY: ZM", "X-Visit-Country: ZA", "X-Visit-Country: YE"));

        assertThat(status).contains(" 200 ");
        assertThat(UPSTREAM.onlyRequestHeader(VisitCountryHeaderFilter.HEADER)).isEmpty();
    }

    @Test
    @DisplayName("조회 빈은 파일도 스레드도 쓰지 않는 구현이다")
    void lookupIsNoOp() {
        assertThat(lookup).isInstanceOf(DisabledVisitCountryLookup.class);
        assertThat(lookup.usable()).isFalse();
    }
}
