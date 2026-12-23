package com.commercefoundry.apigateway.visitcountry;

import com.commercefoundry.apigateway.exception.GatewayErrorCode;
import com.commercefoundry.apigateway.handler.GatewayErrorResponseWriter;
import com.commercefoundry.apigateway.properties.GatewayRequestBodyProperties;
import com.commercefoundry.apigateway.properties.GatewayVisitCountryProperties;
import com.commercefoundry.apigateway.ratelimit.ClientIpResolver;
import com.commercefoundry.apigateway.ratelimit.RateLimitPolicy;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 동의한 유입의 방문 국가를 하류 헤더 {@value #HEADER} 로 싣는다 ({@code security-guide.md} §7-3 "하류 헤더 계약 — X-Visit-Country", #226).
 *
 * <ul>
 *   <li><b>외부가 보낸 같은 이름의 헤더는 언제나 지운다</b> — 모든 라우트에서, 기능이 꺼져 있어도, 대소문자가 달라도, 여러 개여도 전부.
 *       하류는 이 헤더를 게이트웨이가 만든 값으로만 읽는다.</li>
 *   <li>기능이 켜져 있고 · 방문 분석 수집({@link RateLimitPolicy#ANALYTICS_EVENTS})이고 · 조회할 데이터가 있고 · 신뢰 프록시 뒤에서 확인한 공인 주소일 때만 본문을 읽는다.
 *       하나라도 아니면 본문을 건드리지 않고 그대로 보낸다.</li>
 *   <li>읽은 본문이 적격({@link VisitCountryEligibility})이고 조회 결과가 허용 코드면 헤더 <b>한 개</b>를 싣는다. 본문은 받은 바이트 그대로 다시 내보낸다.</li>
 *   <li>본문 해석 · 조회가 실패하면 헤더 없이 보낸다. 국가 미확인이 수집 실패가 되지 않는다.</li>
 * </ul>
 *
 * <p>방문자 주소는 이 필터의 지역 변수로만 있다. 주소와 국가 코드를 로그 · exchange 속성 · MDC · 메트릭에 남기지 않고, 주소는 하류로 보내지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VisitCountryHeaderFilter implements GlobalFilter, Ordered {

    /** 하류 헤더 계약의 이름. operations-service 가 읽는 이름이라 바꾸면 그쪽도 같이 바꾼다. */
    public static final String HEADER = "X-Visit-Country";

    private final GatewayVisitCountryProperties properties;
    private final GatewayRequestBodyProperties requestBodyProperties;
    private final ClientIpResolver clientIpResolver;
    private final VisitCountryLookup lookup;
    private final VisitCountryEligibility eligibility;
    private final GatewayErrorResponseWriter errorResponseWriter;

    /** 요청 제한(HIGHEST+100)과 {@code X-Client-Subject}(HIGHEST+200) 뒤 — 제한에 걸린 요청은 본문을 읽지도 조회하지도 않는다. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 210;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerWebExchange stripped = withoutForgedHeader(exchange);
        return visitorToLookUp(stripped.getRequest())
            .map(visitor -> readAndForward(stripped, chain, visitor))
            .orElseGet(() -> chain.filter(stripped));
    }

    private static ServerWebExchange withoutForgedHeader(ServerWebExchange exchange) {
        // 헤더 이름은 대소문자를 가리지 않는다 — 조회 · 제거가 모두 대소문자 무관이다
        if (!exchange.getRequest().getHeaders().containsHeader(HEADER)) {
            return exchange;
        }
        ServerHttpRequest stripped = exchange.getRequest().mutate().headers(headers -> headers.remove(HEADER)).build();
        return exchange.mutate().request(stripped).build();
    }

    /** 본문을 읽기 전에 정할 수 있는 조건을 모두 본다. */
    private Optional<InetAddress> visitorToLookUp(ServerHttpRequest request) {
        if (!properties.enabled() || !lookup.usable()) {
            return Optional.empty();
        }
        return RateLimitPolicy.match(request.getMethod(), request.getPath().pathWithinApplication())
            .filter(policy -> policy == RateLimitPolicy.ANALYTICS_EVENTS)
            .flatMap(policy -> clientIpResolver.resolveVerifiedVisitor(request))
            .filter(PublicAddress::isPublic);
    }

    /**
     * 본문을 다 받은 뒤 하류로 보낸다. 이 경로의 본문은 {@code GatewayRequestBodySizeFilter} 가 이미 1KiB 로 묶었다.
     * 받는 시간은 그 필터의 chunked 와 같은 상한({@code gateway.request-body.body-read-timeout})을 두고, 넘으면 같은 모양의 408 로 끊는다.
     * 시간 초과 처리는 <b>본문을 받는 단계에만</b> 건다 — 하류에서 난 같은 타입의 예외를 408 로 바꾸지 않게.
     * 받다가 난 오류(연결 끊김)는 그대로 흘린다 — 잘린 본문을 온전한 본문처럼 보내지 않는다.
     */
    private Mono<Void> readAndForward(ServerWebExchange exchange, GatewayFilterChain chain, InetAddress visitor) {
        ServerHttpRequest request = exchange.getRequest();
        return readBody(request)
            .timeout(requestBodyProperties.bodyReadTimeout())
            .onErrorResume(TimeoutException.class, timeout -> rejectSlowBody(exchange).then(Mono.empty()))
            .flatMap(body -> {
                Optional<String> country = countryOf(visitor, request.getHeaders(), body);
                return chain.filter(exchange.mutate().request(withBody(request, body, country, exchange.getResponse().bufferFactory())).build());
            });
    }

    /** 받은 조각은 바로 복사하고 해제한다 — 뒤에서 무엇이 실패해도 해제할 버퍼가 남지 않는다. */
    private static Mono<byte[]> readBody(ServerHttpRequest request) {
        return request.getBody()
            .reduceWith(ByteArrayOutputStream::new, (collected, buffer) -> {
                try {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    collected.writeBytes(bytes);
                    return collected;
                } finally {
                    DataBufferUtils.release(buffer);
                }
            })
            .map(ByteArrayOutputStream::toByteArray);
    }

    private Optional<String> countryOf(InetAddress visitor, HttpHeaders headers, byte[] body) {
        try {
            return eligibility.isEligible(headers, body) ? lookup.countryOf(visitor).filter(IsoCountryCodes::contains) : Optional.empty();
        } catch (RuntimeException failure) {
            // 예외 메시지에는 주소나 본문이 들어 있을 수 있다 — 클래스 이름만 남긴다
            log.debug("visit country skipped. reason={}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static ServerHttpRequest withBody(ServerHttpRequest request, byte[] body, Optional<String> country, DataBufferFactory bufferFactory) {
        ServerHttpRequest forwarded = country.map(code -> request.mutate().header(HEADER, code).build()).orElse(request);
        return new ServerHttpRequestDecorator(forwarded) {
            @Override
            public Flux<DataBuffer> getBody() {
                return body.length == 0 ? Flux.empty() : Flux.defer(() -> Flux.just(bufferFactory.wrap(body)));
            }
        };
    }

    private Mono<Void> rejectSlowBody(ServerWebExchange exchange) {
        log.debug("gateway request rejected. reason=body-read-timeout, timeout={}, method={}",
            requestBodyProperties.bodyReadTimeout(), exchange.getRequest().getMethod());
        exchange.getResponse().getHeaders().set(HttpHeaders.CONNECTION, "close");
        return errorResponseWriter.write(exchange.getResponse(), HttpStatus.REQUEST_TIMEOUT, GatewayErrorCode.BAD_REQUEST);
    }
}
