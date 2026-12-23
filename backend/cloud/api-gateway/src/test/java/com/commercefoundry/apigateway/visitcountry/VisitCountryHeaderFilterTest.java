package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.handler.GatewayErrorResponseWriter;
import com.commercefoundry.apigateway.properties.GatewayClientIpProperties;
import com.commercefoundry.apigateway.properties.GatewayRequestBodyProperties;
import com.commercefoundry.apigateway.properties.GatewayVisitCountryProperties;
import com.commercefoundry.apigateway.ratelimit.ClientIpResolver;
import io.netty.buffer.PooledByteBufAllocator;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.NettyDataBuffer;
import org.springframework.core.io.buffer.NettyDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

/** 본문을 읽고 다시 내보내는 부분을 단위로 본다 — 버퍼 해제 · 수신 시간 · 읽기 오류 · 읽지 않는 조건 (#226). 헤더 계약은 {@link VisitCountryHeaderTest} 가 실제 서버로 본다. */
class VisitCountryHeaderFilterTest {

    private static final String LANDING = "{\"type\":\"PAGE_VIEW\",\"landing\":true,\"consent\":true}";
    private static final Duration READ_TIMEOUT = Duration.ofMillis(200);

    private final NettyDataBufferFactory pooled = new NettyDataBufferFactory(new PooledByteBufAllocator(false));
    private final List<NettyDataBuffer> buffers = new ArrayList<>();
    private final AtomicInteger bodyReads = new AtomicInteger();
    private final StubLookup lookup = new StubLookup();
    private ServerHttpRequest forwarded;

    @Test
    @DisplayName("요청 제한(+100) · X-Client-Subject(+200) 뒤에 돈다")
    void runsAfterRateLimitAndSubject() {
        assertThat(filter(true).getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 210);
    }

    @Test
    @DisplayName("풀 버퍼는 하류로 보내기 전에 모두 해제하고, 같은 바이트를 몇 번이든 다시 내보낸다")
    void releasesBuffersAndReplaysBody() {
        StepVerifier.create(run(filter(true), request(Flux.defer(() -> chunks(LANDING, 9))))).verifyComplete();

        assertThat(buffers).hasSizeGreaterThan(3).allMatch(buffer -> buffer.getNativeBuffer().refCnt() == 0);
        assertThat(bodyOf(forwarded)).isEqualTo(LANDING).isEqualTo(bodyOf(forwarded));
        assertThat(forwarded.getHeaders().get(VisitCountryHeaderFilter.HEADER)).containsExactly("KR");
        assertThat(bodyReads).hasValue(1);
    }

    @Test
    @DisplayName("본문이 수신 시간 안에 끝나지 않으면 408 GATEWAY_004 로 끊고 하류로 보내지 않는다 — 받은 버퍼는 해제돼 있다")
    void slowBodyIsRejected() {
        MockServerWebExchange exchange = request(Flux.defer(() -> chunks("{\"type\":", 4).concatWith(Flux.never())));

        StepVerifier.create(run(filter(true), exchange)).expectComplete().verify(Duration.ofSeconds(10));

        assertThat(forwarded).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.REQUEST_TIMEOUT);
        assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.CONNECTION)).isEqualTo("close");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("GATEWAY_004");
        assertThat(buffers).isNotEmpty().allMatch(buffer -> buffer.getNativeBuffer().refCnt() == 0);
    }

    @Test
    @DisplayName("본문을 받다 끊기면 오류를 그대로 흘린다 — 잘린 본문을 하류로 보내지 않는다")
    void brokenBodyIsNotForwarded() {
        MockServerWebExchange exchange = request(Flux.defer(() -> chunks(LANDING, 9).take(2).concatWith(Flux.error(new IOException("closed")))));

        StepVerifier.create(run(filter(true), exchange)).verifyError(IOException.class);

        assertThat(forwarded).isNull();
        assertThat(buffers).allMatch(buffer -> buffer.getNativeBuffer().refCnt() == 0);
    }

    @Test
    @DisplayName("본문을 받는 중에 클라이언트가 취소하면 하류로 보내지 않고, 받은 버퍼는 해제돼 있다")
    void cancelledBodyIsNotForwarded() {
        MockServerWebExchange exchange = request(Flux.defer(() -> chunks(LANDING, 9).take(2).concatWith(Flux.never())));

        // 기다리는 단계가 없으면 본문을 요청하기 전에 취소돼 받는 중의 취소를 보지 못한다
        StepVerifier.create(run(filter(true), exchange)).expectSubscription().expectNoEvent(Duration.ofMillis(50)).thenCancel().verify(Duration.ofSeconds(10));

        assertThat(forwarded).isNull();
        assertThat(lookup.calls).hasValue(0);
        assertThat(buffers).hasSize(2).allMatch(buffer -> buffer.getNativeBuffer().refCnt() == 0);
    }

    @Test
    @DisplayName("하류에서 난 시간 초과는 408 로 바꾸지 않는다")
    void downstreamTimeoutIsNotTranslated() {
        MockServerWebExchange exchange = request(Flux.defer(() -> chunks(LANDING, 9)));

        StepVerifier.create(filter(true).filter(exchange, downstream -> Mono.error(new TimeoutException()))).verifyError(TimeoutException.class);

        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    @DisplayName("본문이 없으면 빈 본문 그대로 보낸다")
    void emptyBodyIsForwarded() {
        StepVerifier.create(run(filter(true), request(Flux.empty()))).verifyComplete();

        assertThat(bodyOf(forwarded)).isEmpty();
        assertThat(lookup.calls).hasValue(0);
    }

    @ParameterizedTest
    @CsvSource({
        // 메서드, 경로, 켜짐, 데이터 있음, 피어
        "POST, /api/v1/analytics/events, false, true, 10.0.0.5", "POST, /api/v1/analytics/events, true, false, 10.0.0.5",
        "POST, /api/v1/analytics/events, true, true, 203.0.113.9", "GET, /api/v1/analytics/events, true, true, 10.0.0.5",
        "POST, /api/v1/carts/me/items, true, true, 10.0.0.5", "POST, /api/v1/products, true, true, 10.0.0.5"
    })
    @DisplayName("조건 하나라도 맞지 않으면 본문을 구독하지 않고 요청을 그대로 넘긴다")
    void bodyIsUntouchedWhenNotNeeded(String method, String path, boolean enabled, boolean usable, String peer) {
        lookup.usable = usable;
        MockServerWebExchange exchange = exchange(method, path, peer, Flux.defer(() -> chunks(LANDING, 9)));

        StepVerifier.create(run(filter(enabled), exchange)).verifyComplete();

        assertThat(forwarded).isSameAs(exchange.getRequest());
        assertThat(bodyReads).hasValue(0);
        assertThat(lookup.calls).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"kr", "KOR", "XX", "EU", "", "K R"})
    @DisplayName("ISO 3166-1 alpha-2 대문자 목록에 없는 조회 결과는 싣지 않는다")
    void nonIsoResultIsDropped(String code) {
        lookup.country = code;

        StepVerifier.create(run(filter(true), request(Flux.defer(() -> chunks(LANDING, 9))))).verifyComplete();

        assertThat(lookup.calls).hasValue(1);
        assertThat(forwarded.getHeaders().containsHeader(VisitCountryHeaderFilter.HEADER)).isFalse();
        assertThat(bodyOf(forwarded)).isEqualTo(LANDING);
    }

    private VisitCountryHeaderFilter filter(boolean enabled) {
        GatewayClientIpProperties clientIp = new GatewayClientIpProperties(true, List.of("10.0.0.0/8"), GatewayIntegrationTest.TEST_CLIENT_IP_HASH_KEY);
        JsonMapper jsonMapper = JsonMapper.builder().build();
        return new VisitCountryHeaderFilter(
            new GatewayVisitCountryProperties(enabled, "/srv/geoip/country.mmdb", Duration.ofDays(45), Duration.ofMinutes(5), "country.iso_code", DataSize.ofMegabytes(32)),
            new GatewayRequestBodyProperties(DataSize.ofMegabytes(2), DataSize.ofMegabytes(32), READ_TIMEOUT, DataSize.ofMegabytes(4), Duration.ofSeconds(5)),
            new ClientIpResolver(clientIp), lookup, new VisitCountryEligibility(jsonMapper), new GatewayErrorResponseWriter(jsonMapper));
    }

    private Mono<Void> run(VisitCountryHeaderFilter filter, MockServerWebExchange exchange) {
        return filter.filter(exchange, downstream -> {
            forwarded = downstream.getRequest();
            return Mono.empty();
        });
    }

    private MockServerWebExchange request(Flux<DataBuffer> body) {
        return exchange("POST", "/api/v1/analytics/events", "10.0.0.5", body);
    }

    private MockServerWebExchange exchange(String method, String path, String peer, Flux<DataBuffer> body) {
        return MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.valueOf(method), path)
            .remoteAddress(new InetSocketAddress(peer, 40000))
            .header("X-Forwarded-For", "198.51.100.7")
            .header(HttpHeaders.CONTENT_TYPE, "application/json")
            .body(body.doOnSubscribe(subscription -> bodyReads.incrementAndGet())));
    }

    private Flux<DataBuffer> chunks(String text, int size) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return Flux.range(0, (bytes.length + size - 1) / size).map(index -> {
            NettyDataBuffer buffer = pooled.allocateBuffer(size);
            buffer.write(bytes, index * size, Math.min(size, bytes.length - index * size));
            buffers.add(buffer);
            return buffer;
        });
    }

    private static String bodyOf(ServerHttpRequest request) {
        return DataBufferUtils.join(request.getBody()).map(buffer -> buffer.toString(StandardCharsets.UTF_8)).defaultIfEmpty("").block();
    }

    private static final class StubLookup implements VisitCountryLookup {

        private final AtomicInteger calls = new AtomicInteger();
        private boolean usable = true;
        private String country = "KR";

        @Override
        public boolean usable() {
            return usable;
        }

        @Override
        public Optional<String> countryOf(InetAddress address) {
            calls.incrementAndGet();
            return Optional.of(country);
        }
    }
}
