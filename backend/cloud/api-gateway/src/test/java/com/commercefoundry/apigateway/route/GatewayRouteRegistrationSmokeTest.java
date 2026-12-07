package com.commercefoundry.apigateway.route;

import static com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.failure;
import static com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.requireRegistration;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.Failure;
import com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.Service;
import com.commercefoundry.apigateway.security.AccessTokenRevocationChecker;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import com.netflix.discovery.EurekaClient;
import com.netflix.discovery.shared.Application;
import com.netflix.discovery.shared.Applications;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.netflix.eureka.EurekaClientConfigBean;
import org.springframework.cloud.netflix.eureka.reactive.EurekaReactiveDiscoveryClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** 실제 서비스 라우트·기본 YAML과 합성 Eureka 등록의 계약을 확인한다 (#1243). */
@GatewayIntegrationTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "server.address=127.0.0.1",
    "spring.autoconfigure.exclude=org.springframework.cloud.client.discovery.simple.reactive.SimpleReactiveDiscoveryClientAutoConfiguration"
})
@Import(GatewayRouteRegistrationSmokeTest.SmokeConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayRouteRegistrationSmokeTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    // ServiceRoute 에서 기대값을 만들지 않는다. 샘플은 각 서비스가 제공하는 읽기 경로다.
    private static final Map<Service, List<ReadRequest>> REQUESTS = Map.of(
        Service.AUTH, List.of(new ReadRequest("/api/v1/members/me", MemberRole.CUSTOMER)),
        Service.PRODUCT, List.of(new ReadRequest("/api/v1/categories", null)),
        Service.ORDER, List.of(new ReadRequest("/api/v1/carts/me", MemberRole.CUSTOMER)),
        Service.PAYMENT, List.of(new ReadRequest("/api/v1/admin/payments", MemberRole.ADMIN)),
        Service.DELIVERY, List.of(new ReadRequest("/api/v1/shipping-fees/policy", null)),
        Service.OPERATIONS, List.of(
            new ReadRequest("/api/v1/store/profile", null),
            new ReadRequest("/api/v1/admin/store/profile", MemberRole.ADMIN),
            new ReadRequest("/api/v1/admin/notifications/unread-count", MemberRole.ADMIN)),
        Service.SUPPORT, List.of(new ReadRequest("/api/v1/admin/support/conversations", MemberRole.ADMIN)));

    @LocalServerPort
    private int port;

    @Autowired
    private RouteLocator routeLocator;

    @Autowired
    private SyntheticRegistry registry;

    @ParameterizedTest
    @EnumSource(Service.class)
    @DisplayName("실제 서비스 이름과 합성 Eureka 등록을 확인하고 대표 GET을 서비스별 합성 하류로 전달한다")
    void routesToTheRegisteredService(Service service) {
        requireApplicationName(service);
        requireRegistration(registry.applications, service);

        WebClient gateway = WebClient.create("http://" + LOOPBACK + ":" + port);
        for (ReadRequest request : REQUESTS.get(service)) {
            requireRoute(service, request.path());
            requireUpstreamResponse(gateway, service, request);
        }
    }

    private static void requireApplicationName(Service service) {
        // 모듈 밖 실제 기본 YAML을 정적으로 읽는다. Spring 환경에 넣거나 import/환경변수를 해석하지 않는다.
        Path config = Path.of("../../service", service.id(), "src/main/resources/application.yml");
        List<Object> names;
        try {
            names = new YamlPropertySourceLoader().load("serviceApplication", new FileSystemResource(config)).stream()
                .map(source -> source.getProperty("spring.application.name"))
                .filter(Objects::nonNull)
                .toList();
        } catch (IOException | RuntimeException exception) {
            throw failure(service, Failure.APPLICATION_NAME_UNREADABLE);
        }
        if (names.size() != 1 || !service.matchesName(names.getFirst())) {
            throw failure(service, Failure.APPLICATION_NAME_MISMATCH);
        }
    }

    private void requireRoute(Service service, String path) {
        // HTTP 요청 전 실제 라우트를 확인해 지정한 합성 대상만 조회한다.
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
        List<Route> matches;
        try {
            matches = routeLocator.getRoutes()
                .filterWhen(route -> route.getPredicate().apply(exchange))
                .collectList()
                .block(TIMEOUT);
        } catch (RuntimeException exception) {
            throw failure(service, Failure.ROUTE_LOOKUP_FAILED);
        }
        if (matches.size() != 1 || !service.id().equals(matches.getFirst().getId())) {
            throw failure(service, Failure.ROUTE_ID_MISMATCH);
        }
        if (!("lb://" + service.id()).equals(matches.getFirst().getUri().toString())) {
            throw failure(service, Failure.ROUTE_DESTINATION_MISMATCH);
        }
    }

    private static void requireUpstreamResponse(WebClient gateway, Service service, ReadRequest request) {
        boolean matches;
        try {
            matches = Boolean.TRUE.equals(gateway.get().uri(request.path())
                .headers(headers -> {
                    if (request.role() != null) {
                        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, request.role()).tokenValue();
                        headers.setBearerAuth(token);
                    }
                })
                .exchangeToMono(response -> response.bodyToMono(String.class)
                    .map(body -> response.statusCode().isSameCodeAs(HttpStatus.OK) && service.id().equals(body)))
                .block(TIMEOUT));
        } catch (RuntimeException exception) {
            throw failure(service, Failure.ROUTING_FAILED);
        }
        if (!matches) {
            throw failure(service, Failure.ROUTING_FAILED);
        }
    }

    private record ReadRequest(String path, MemberRole role) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SmokeConfig {

        @Bean
        SyntheticRegistry syntheticRegistry() {
            return new SyntheticRegistry();
        }

        @Bean
        EurekaReactiveDiscoveryClient syntheticDiscoveryClient(SyntheticRegistry registry) {
            // Netflix 클라이언트의 원격 전송 없이 실제 Spring Cloud 어댑터와 Eureka VIP 인덱스를 사용한다.
            EurekaClient client = mock(EurekaClient.class);
            when(client.getApplications()).thenReturn(registry.applications);
            when(client.getInstancesByVipAddress(anyString(), eq(false))).thenAnswer(
                invocation -> registry.applications.getInstancesByVirtualHostName(invocation.getArgument(0)));
            return new EurekaReactiveDiscoveryClient(client, new EurekaClientConfigBean());
        }

        @Bean
        @Primary
        AccessTokenRevocationChecker smokeRevocationChecker() {
            return jti -> Mono.just(false);
        }
    }

    /** Spring 테스트 컨텍스트가 서비스별 루프백 서버의 수명을 관리한다. */
    private static final class SyntheticRegistry implements AutoCloseable {

        private final Applications applications = new Applications();
        private final List<HttpServer> upstreams = new ArrayList<>();

        SyntheticRegistry() {
            for (Service service : Service.values()) {
                try {
                    HttpServer upstream = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
                    upstreams.add(upstream);
                    upstream.createContext("/", exchange -> respond(service, exchange));
                    upstream.start();

                    InstanceInfo instance = InstanceInfo.Builder.newBuilder()
                        .setInstanceId("smoke-" + service.id())
                        .setAppName(service.id())
                        .setVIPAddressDeser(service.id())
                        .setHostName(LOOPBACK)
                        .setIPAddr(LOOPBACK)
                        .setPort(upstream.getAddress().getPort())
                        .setStatus(InstanceStatus.UP)
                        .build();
                    applications.addApplication(new Application(service.id().toUpperCase(Locale.ROOT), List.of(instance)));
                } catch (IOException | RuntimeException exception) {
                    close();
                    throw failure(service, Failure.SYNTHETIC_UPSTREAM_FAILED);
                }
            }
            applications.shuffleInstances(true);
        }

        private static void respond(Service service, HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                if (!"GET".equals(exchange.getRequestMethod()) || REQUESTS.get(service).stream().noneMatch(request -> request.path().equals(path))) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] marker = service.id().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                exchange.sendResponseHeaders(200, marker.length);
                exchange.getResponseBody().write(marker);
            }
        }

        @Override
        public void close() {
            upstreams.forEach(upstream -> upstream.stop(0));
        }
    }
}
