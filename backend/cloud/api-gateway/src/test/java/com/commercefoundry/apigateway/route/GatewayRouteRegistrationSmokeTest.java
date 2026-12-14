package com.commercefoundry.apigateway.route;

import static com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.failure;
import static com.commercefoundry.apigateway.route.EurekaRegistrationSmoke.requireRegistration;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.fasterxml.jackson.annotation.JsonProperty;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import com.netflix.discovery.EurekaClient;
import com.netflix.discovery.shared.Application;
import com.netflix.discovery.shared.Applications;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 서비스 라우트·기본 YAML과 합성 Eureka 등록의 계약을 확인한다 (#1243). */
@GatewayIntegrationTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "server.address=127.0.0.1",
    "spring.cloud.loadbalancer.cache.enabled=false",
    "gateway.client-ip.enabled=false",
    "gateway.client-ip.trusted-proxies=",
    "gateway.client-ip.hash-key=",
    "spring.autoconfigure.exclude=org.springframework.cloud.client.discovery.simple.reactive.SimpleReactiveDiscoveryClientAutoConfiguration"
})
@Import(GatewayRouteRegistrationSmokeTest.SmokeConfig.class)
// 각 사례가 동일한 operations-service의 Eureka 스냅샷을 바꾼다.
@Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayRouteRegistrationSmokeTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final ReadRequest PUBLIC_PROFILE = new ReadRequest("/api/v1/store/profile", null);
    private static final ReadRequest UNREAD_COUNT = new ReadRequest("/api/v1/admin/notifications/unread-count", MemberRole.ADMIN);

    // ServiceRoute 에서 기대값을 만들지 않는다. 샘플은 각 서비스가 제공하는 읽기 경로다.
    private static final Map<Service, List<ReadRequest>> REQUESTS = Map.of(
        Service.AUTH, List.of(new ReadRequest("/api/v1/members/me", MemberRole.CUSTOMER)),
        Service.PRODUCT, List.of(new ReadRequest("/api/v1/categories", null)),
        Service.ORDER, List.of(new ReadRequest("/api/v1/carts/me", MemberRole.CUSTOMER)),
        Service.PAYMENT, List.of(new ReadRequest("/api/v1/admin/payments", MemberRole.ADMIN)),
        Service.DELIVERY, List.of(new ReadRequest("/api/v1/shipping-fees/policy", null)),
        Service.OPERATIONS, List.of(
            PUBLIC_PROFILE,
            new ReadRequest("/api/v1/admin/store/profile", MemberRole.ADMIN),
            UNREAD_COUNT),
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
        requireReadiness(service, REQUESTS.get(service));
    }

    @ParameterizedTest(name = "operations-service {1} [{0}] -> HTTP 503 GATEWAY_002")
    @CsvSource({
        "MISSING, REGISTRATION_MISSING",
        "DOWN, REGISTRATION_NOT_UP",
        "WRONG_GROUP, REGISTRATION_NAME_MISMATCH",
        "WRONG_VIP, ROUTING_FAILED"
    })
    void distinguishesRegistrationFailureFromRoutingFailure(OperationsFixture fixture, Failure expectedFailure) {
        Applications healthy = registry.applications;
        registry.applications = operationsSnapshot(healthy, fixture);
        try {
            assertThatThrownBy(() -> requireReadiness(Service.OPERATIONS, List.of(UNREAD_COUNT)))
                .isExactlyInstanceOf(AssertionError.class)
                .hasMessage("operations-service " + expectedFailure.name())
                .hasNoCause();

            // 배포 판정은 등록 실패에서 멈춘다. 여기서는 독립적인 HTTP 관측을 남긴다.
            requireRoute(Service.OPERATIONS, UNREAD_COUNT.path());
            var response = readRequest(gateway(), UNREAD_COUNT)
                .exchangeToMono(result -> result.toEntity(JsonNode.class))
                .block(TIMEOUT);

            assertThat(response).isNotNull();
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            JsonNode body = response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.path("dataHeader").path("resultCode").asString()).isEqualTo("GATEWAY_002");
        } finally {
            registry.applications = healthy;
        }
    }

    @Test
    @DisplayName("부분 등록과 응답 전 하류 연결 종료를 한 스냅샷에서 서비스별로 구분한다")
    void distinguishesPartialRegistrationFromUpstreamDisconnect() throws IOException {
        Applications healthy = registry.applications;
        var requestsReceived = new AtomicInteger();
        HttpServer unavailable = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        try {
            unavailable.createContext(PUBLIC_PROFILE.path(), exchange -> {
                try (exchange) {
                    if ("GET".equals(exchange.getRequestMethod()) && PUBLIC_PROFILE.path().equals(exchange.getRequestURI().getRawPath())) {
                        requestsReceived.incrementAndGet();
                    }
                    // 상태 코드나 오류 본문을 보내기 전에 하류 연결을 닫는다.
                }
            });
            unavailable.start();

            Applications partial = snapshotWithout(healthy, List.of(Service.DELIVERY, Service.OPERATIONS));
            var operations = loopbackInstance(Service.OPERATIONS, unavailable.getAddress().getPort(),
                Service.OPERATIONS.id(), InstanceStatus.UP);
            partial.addApplication(new Application(Service.OPERATIONS.id().toUpperCase(Locale.ROOT), List.of(operations)));
            partial.shuffleInstances(true);
            registry.applications = partial;

            assertThatThrownBy(() -> requireReadiness(Service.DELIVERY, REQUESTS.get(Service.DELIVERY)))
                .isExactlyInstanceOf(AssertionError.class)
                .hasMessage("delivery-service REGISTRATION_MISSING")
                .hasNoCause();
            requireReadiness(Service.PRODUCT, REQUESTS.get(Service.PRODUCT));

            requireRegistration(partial, Service.OPERATIONS);
            assertThatThrownBy(() -> requireReadiness(Service.OPERATIONS, List.of(PUBLIC_PROFILE)))
                .isExactlyInstanceOf(AssertionError.class)
                .hasMessage("operations-service ROUTING_FAILED")
                .hasNoCause();
            int readinessRequests = requestsReceived.get();
            assertThat(readinessRequests).isPositive();

            var response = readRequest(gateway(), PUBLIC_PROFILE)
                .exchangeToMono(result -> result.toEntity(JsonNode.class))
                .block(TIMEOUT);
            assertThat(requestsReceived.get()).isGreaterThan(readinessRequests);
            assertThat(response).isNotNull();
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            JsonNode body = response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.path("dataHeader").path("resultCode").asString()).isEqualTo("GATEWAY_005");
        } finally {
            registry.applications = healthy;
            unavailable.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(ProbeFixture.class)
    @DisplayName("Eureka 등록 성공 뒤 익명 프로필 실행 진입점의 실제 종료 코드를 확인한다")
    void deployProbeReportsThePublicRouteAfterRegistration(ProbeFixture fixture) throws Exception {
        Applications healthy = registry.applications;
        try {
            registry.profileResponse = fixture.profileResponse;
            if (fixture == ProbeFixture.WRONG_VIP) {
                registry.applications = operationsSnapshot(healthy, OperationsFixture.WRONG_VIP);
            }
            requireRegistration(registry.applications, Service.OPERATIONS);
            requireRoute(Service.OPERATIONS, PUBLIC_PROFILE.path());

            ProbeResult result = runProbe(Integer.toString(port));
            assertThat(result).isEqualTo(new ProbeResult(fixture.exitCode, "operations-service " + fixture.diagnostic));
        } finally {
            registry.applications = healthy;
            registry.profileResponse = null;
        }
    }

    @ParameterizedTest
    @EnumSource(AdminProbeFixture.class)
    @DisplayName("Eureka 등록 뒤 인증 알림 프로브가 같은 루프백 경로의 성공과 실패를 구분한다")
    void deployProbeReportsTheAdminRouteAfterRegistration(AdminProbeFixture fixture) throws Exception {
        Applications healthy = registry.applications;
        int before = registry.unreadRequests.get();
        String bearer = switch (fixture) {
            case UNAUTHORIZED -> "invalid-synthetic-jwt";
            case FORBIDDEN -> token(MemberRole.CUSTOMER);
            default -> token(MemberRole.ADMIN);
        };
        try {
            registry.unreadProbe = new UnreadProbe(fixture.response, ("Bearer " + bearer)::equals);
            if (fixture == AdminProbeFixture.WRONG_VIP) {
                registry.applications = operationsSnapshot(healthy, OperationsFixture.WRONG_VIP);
            }
            requireRegistration(registry.applications, Service.OPERATIONS);
            requireRoute(Service.OPERATIONS, UNREAD_COUNT.path());

            ProbeResult result = runProbe(bearer, "--admin-unread-count", Integer.toString(port));
            assertThat(result.exitCode()).isEqualTo(fixture.exitCode);
            // 기대하지 않은 프로브 출력이 있더라도 인증값이나 응답 원문을 실패 메시지에 넣지 않는다.
            assertThat(result.diagnostic().equals("operations-service " + fixture.diagnostic))
                .as("인증 프로브가 고정 진단 한 줄만 반환한다").isTrue();
            assertThat(registry.unreadRequests.get() - before).isEqualTo(fixture.upstreamRequests);
        } finally {
            registry.applications = healthy;
            registry.unreadProbe = null;
        }
    }

    @Test
    void deployProbeRejectsMissingSyntheticCredential() throws Exception {
        ProbeResult result = runProbe(null, "--admin-unread-count", Integer.toString(port));
        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.diagnostic().equals("operations-service INVALID_SYNTHETIC_CREDENTIAL")).isTrue();
    }

    @Test
    void deployProbeRejectsAnExplicitHostWithoutEchoingIt() throws Exception {
        assertThat(runProbe("http://synthetic.example:1234/ignored"))
            .isEqualTo(new ProbeResult(2, "operations-service INVALID_LOOPBACK_PORT"));
    }

    private static ProbeResult runProbe(String portArgument) throws Exception {
        return runProbe(null, portArgument);
    }

    private static ProbeResult runProbe(String bearer, String... arguments) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        // 실제 CLI에 필요한 클래스만 전달해 Windows의 프로세스 명령 길이도 줄인다.
        String classpath = String.join(File.pathSeparator, classPathEntry(GatewayDeployRouteProbe.class), classPathEntry(JsonMapper.class),
            classPathEntry(JacksonException.class), classPathEntry(JsonProperty.class));
        var command = new ArrayList<>(List.of(java.toString(), "-cp", classpath, GatewayDeployRouteProbe.class.getName()));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command);
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
        builder.redirectErrorStream(true);
        Process child = builder.start();
        try {
            try (var input = child.getOutputStream()) {
                if (bearer != null) {
                    input.write(bearer.getBytes(StandardCharsets.US_ASCII));
                }
            }
            assertThat(child.waitFor(20, SECONDS)).as("루프백 프로브 프로세스 종료").isTrue();
            return new ProbeResult(child.exitValue(), new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip());
        } finally {
            child.destroyForcibly();
        }
    }

    private static String classPathEntry(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    private void requireReadiness(Service service, List<ReadRequest> requests) {
        requireApplicationName(service);
        requireRegistration(registry.applications, service);

        WebClient gateway = gateway();
        for (ReadRequest request : requests) {
            requireRoute(service, request.path());
            requireUpstreamResponse(gateway, service, request);
        }
    }

    private WebClient gateway() {
        return WebClient.create("http://" + LOOPBACK + ":" + port);
    }

    private static Applications operationsSnapshot(Applications healthy, OperationsFixture fixture) {
        Applications snapshot = snapshotWithout(healthy, List.of(Service.OPERATIONS));
        if (fixture != OperationsFixture.MISSING) {
            var original = healthy.getRegisteredApplications(Service.OPERATIONS.id()).getInstances().getFirst();
            String group = fixture == OperationsFixture.WRONG_GROUP ? "synthetic-other-service" : Service.OPERATIONS.id();
            String vip = switch (fixture) {
                case WRONG_GROUP, WRONG_VIP -> "synthetic-other-service";
                default -> Service.OPERATIONS.id();
            };
            InstanceStatus status = fixture == OperationsFixture.DOWN ? InstanceStatus.DOWN : InstanceStatus.UP;
            InstanceInfo instance = loopbackInstance(Service.OPERATIONS, original.getPort(), vip, status);
            snapshot.addApplication(new Application(group.toUpperCase(Locale.ROOT), List.of(instance)));
        }
        snapshot.shuffleInstances(true);
        return snapshot;
    }

    private static Applications snapshotWithout(Applications source, List<Service> omitted) {
        Applications snapshot = new Applications();
        for (Application application : source.getRegisteredApplications()) {
            if (omitted.stream().noneMatch(service -> service.matchesName(application.getName()))) {
                snapshot.addApplication(new Application(application.getName(), application.getInstancesAsIsFromEureka()));
            }
        }
        return snapshot;
    }

    private static InstanceInfo loopbackInstance(Service service, int port, String vip, InstanceStatus status) {
        return InstanceInfo.Builder.newBuilder()
            .setInstanceId("smoke-" + service.id())
            .setAppName(service.id())
            .setVIPAddressDeser(vip)
            .setHostName(LOOPBACK)
            .setIPAddr(LOOPBACK)
            .setPort(port)
            .setStatus(status)
            .build();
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
            matches = Boolean.TRUE.equals(readRequest(gateway, request)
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

    private static WebClient.RequestHeadersSpec<?> readRequest(WebClient gateway, ReadRequest request) {
        return gateway.get().uri(request.path()).headers(headers -> {
            if (request.role() != null) {
                headers.setBearerAuth(token(request.role()));
            }
        });
    }

    private static String token(MemberRole role) {
        return TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static ProbeResponse unreadSuccess(String body) {
        return new ProbeResponse(200, """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},"dataBody":%s}
            """.formatted(body));
    }

    private enum AdminProbeFixture {
        HEALTHY(unreadSuccess("{\"count\":0}"), 0, "ROUTE_REACHED HTTP_200", 1),
        UNAUTHORIZED(HEALTHY.response, 1, "AUTHENTICATION_FAILED HTTP_401", 0),
        FORBIDDEN(HEALTHY.response, 1, "AUTHORIZATION_FAILED HTTP_403", 0),
        WRONG_VIP(HEALTHY.response, 1, "ROUTING_FAILED HTTP_503 GATEWAY_002", 0),
        OTHER_UNAVAILABLE(new ProbeResponse(503, """
            {"dataHeader":{"success":false,"resultCode":"SYNTHETIC_FAILURE","resultMessage":"GATEWAY_002 synthetic-marker"}}
            """), 1, "UNEXPECTED_RESPONSE HTTP_503", 1),
        MISSING_COUNT(unreadSuccess("{\"description\":\"synthetic-marker\"}"), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        INVALID_COUNT(unreadSuccess("{\"count\":\"2\"}"), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        NEGATIVE_COUNT(unreadSuccess("{\"count\":-1}"), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        OVERFLOW_COUNT(unreadSuccess("{\"count\":9223372036854775808}"), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        DUPLICATE_COUNT(unreadSuccess("{\"count\":0,\"count\":2}"), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        MISSING_HEADER_FIELD(new ProbeResponse(200, """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null},"dataBody":{"count":2}}
            """), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1),
        CONFLICTING_HEADER(new ProbeResponse(200, """
            {"dataHeader":{"success":true,"resultCode":"SYNTHETIC_FAILURE","resultMessage":null,"fieldErrors":null},"dataBody":{"count":2}}
            """), 1, "INVALID_SUCCESS_ENVELOPE HTTP_200", 1);

        private final ProbeResponse response;
        private final int exitCode;
        private final String diagnostic;
        private final int upstreamRequests;

        AdminProbeFixture(ProbeResponse response, int exitCode, String diagnostic, int upstreamRequests) {
            this.response = response;
            this.exitCode = exitCode;
            this.diagnostic = diagnostic;
            this.upstreamRequests = upstreamRequests;
        }
    }

    private record UnreadProbe(ProbeResponse response, Predicate<String> acceptsBearer) {
    }

    private enum ProbeFixture {
        HEALTHY(new ProbeResponse(200, """
            {"dataHeader":{"success":true},"dataBody":{"storeName":"synthetic-profile"}}
            """), 0, "ROUTE_REACHED HTTP_200"),
        NOT_CONFIGURED(new ProbeResponse(404, """
            {"dataHeader":{"success":false,"resultCode":"STORE_PROFILE_001","resultMessage":"synthetic-marker"}}
            """), 0, "ROUTE_REACHED HTTP_404 STORE_PROFILE_001"),
        OTHER_NOT_FOUND(new ProbeResponse(404, """
            {"dataHeader":{"success":false,"resultCode":"COMMON_001","resultMessage":"STORE_PROFILE_001 synthetic-marker"}}
            """), 1, "UNEXPECTED_RESPONSE HTTP_404"),
        HEADER_ONLY(new ProbeResponse(200, """
            {"dataHeader":{"success":true}}
            """), 1, "UNEXPECTED_RESPONSE HTTP_200"),
        TRUNCATED(new ProbeResponse(200, """
            {"dataHeader":{"success":true},"dataBody":{}}
            """, 10), 1, "TRANSPORT_FAILED"),
        WRONG_VIP(null, 1, "ROUTING_FAILED HTTP_503 GATEWAY_002");

        private final ProbeResponse profileResponse;
        private final int exitCode;
        private final String diagnostic;

        ProbeFixture(ProbeResponse profileResponse, int exitCode, String diagnostic) {
            this.profileResponse = profileResponse;
            this.exitCode = exitCode;
            this.diagnostic = diagnostic;
        }
    }

    private record ProbeResponse(int status, String body, int missingBytes) {

        ProbeResponse(int status, String body) {
            this(status, body, 0);
        }
    }

    private record ProbeResult(int exitCode, String diagnostic) {
    }

    private enum OperationsFixture {
        MISSING, DOWN, WRONG_GROUP, WRONG_VIP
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
            when(client.getApplications()).thenAnswer(invocation -> registry.applications);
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

        private volatile Applications applications = new Applications();
        private volatile ProbeResponse profileResponse;
        private volatile UnreadProbe unreadProbe;
        private final AtomicInteger unreadRequests = new AtomicInteger();
        private final List<HttpServer> upstreams = new ArrayList<>();

        SyntheticRegistry() {
            for (Service service : Service.values()) {
                try {
                    HttpServer upstream = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
                    upstreams.add(upstream);
                    upstream.createContext("/", exchange -> respond(service, exchange));
                    upstream.start();

                    InstanceInfo instance = loopbackInstance(service, upstream.getAddress().getPort(), service.id(), InstanceStatus.UP);
                    applications.addApplication(new Application(service.id().toUpperCase(Locale.ROOT), List.of(instance)));
                } catch (IOException | RuntimeException exception) {
                    close();
                    throw failure(service, Failure.SYNTHETIC_UPSTREAM_FAILED);
                }
            }
            applications.shuffleInstances(true);
        }

        private void respond(Service service, HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                if (!"GET".equals(exchange.getRequestMethod()) || REQUESTS.get(service).stream().noneMatch(request -> request.path().equals(path))) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                var profile = profileResponse;
                if (service == Service.OPERATIONS && PUBLIC_PROFILE.path().equals(path) && profile != null) {
                    if (exchange.getRequestHeaders().containsKey(HttpHeaders.AUTHORIZATION)) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    respondWithEnvelope(exchange, profile);
                    return;
                }
                var unread = unreadProbe;
                if (service == Service.OPERATIONS && UNREAD_COUNT.path().equals(path) && unread != null) {
                    unreadRequests.incrementAndGet();
                    var authorization = exchange.getRequestHeaders().get(HttpHeaders.AUTHORIZATION);
                    if (authorization == null || authorization.size() != 1 || !unread.acceptsBearer().test(authorization.getFirst())) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    respondWithEnvelope(exchange, unread.response());
                    return;
                }
                byte[] marker = service.id().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                exchange.sendResponseHeaders(200, marker.length);
                exchange.getResponseBody().write(marker);
            }
        }

        private static void respondWithEnvelope(HttpExchange exchange, ProbeResponse response) throws IOException {
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), body.length + response.missingBytes());
            exchange.getResponseBody().write(body);
        }

        @Override
        public void close() {
            upstreams.forEach(upstream -> upstream.stop(0));
        }
    }
}
