package com.commercefoundry.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.security.AccessTokenRevocationChecker;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * 회원 · 클라이언트 IP 단위 요청 제한을 실제 서버 · 보안 체인 · 라우팅으로 본다 ({@code security-guide.md} §7-3). 하류는 받은 경로를 기록하는 가짜 서비스다.
 * 제한기는 스텁({@link StubBucketRateLimiter})으로 바꿔 허용 · 거절을 정한다 — 실제 토큰 버킷은 {@link RedisBucketRateLimiterTest} 가 실제 Redis 로 본다.
 *
 * <p>비로그인 IP 계수는 기본 끔이라 여기서 켠다. 끈 기본값에서 토큰 없는 요청을 세지 않는 것은 {@code GatewayRateLimitFilterTest} · {@link ClientIpDefaultDisabledTest} 가 본다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = {GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY})
@Import(GatewayRateLimitTest.StubConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayRateLimitTest {

    private static final List<String> SERVICE_IDS = List.of(
        "auth-service", "product-service", "order-service", "payment-service", "delivery-service", "operations-service", "support-service");
    private static final String CART_ITEMS = "/api/v1/carts/me/items";
    private static final String ORDERS = "/api/v1/orders";
    private static final String ORDER_QUOTES = "/api/v1/orders/quotes";
    private static final String PUBLIC_PAGES = "/api/v1/pages";
    private static final String PUBLIC_PAGE = PUBLIC_PAGES + "/1";
    private static final String ADMIN_PAGES = "/api/v1/admin/pages";
    private static final String ADMIN_PAGE = ADMIN_PAGES + "/1";
    private static final String PAGE_VERSIONS = ADMIN_PAGE + "/versions";
    private static final String PAGE_VERSION = PAGE_VERSIONS + "/2";
    private static final String PAGE_PUBLICATION = ADMIN_PAGE + "/publication";
    private static final String PAGE_PUBLICATIONS = ADMIN_PAGE + "/publications";
    private static final String PAGE_RESTORATION = PAGE_PUBLICATIONS + "/2/restoration";
    private static final String PAGE_IMAGE_UPLOADS = ADMIN_PAGE + "/image-uploads";
    private static final String PAGE_IMAGE_UPLOAD_CONFIRM = PAGE_IMAGE_UPLOADS + "/0b6f2c1e-5d1a-4c7e-9f3a-2b8d4e6f1a3c.webp/confirm";
    private static final String PAGE_ASSET = ADMIN_PAGE + "/assets/7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final Queue<String> UPSTREAM_PATHS = new ConcurrentLinkedQueue<>();
    private static final HttpServer UPSTREAM = startUpstream();

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private StubBucketRateLimiter rateLimiter;

    @Autowired
    private ClientIpHasher clientIpHasher;

    @DynamicPropertySource
    static void registerServiceInstances(DynamicPropertyRegistry registry) {
        String upstreamUri = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        for (String serviceId : SERVICE_IDS) {
            registry.add("spring.cloud.discovery.client.simple.instances." + serviceId + "[0].uri", () -> upstreamUri);
        }
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @BeforeEach
    void reset() {
        UPSTREAM_PATHS.clear();
        rateLimiter.reset();
    }

    @Test
    @DisplayName("한도를 넘은 장바구니 쓰기는 429 + GATEWAY_006 + Retry-After 이고 하류에 닿지 않는다")
    void deniedCartWriteIsRejectedBeforeDownstream() {
        rateLimiter.deny = true;

        post(CART_ITEMS, BEARER + token())
            .expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "1")
            .expectHeader().contentType(MediaType.APPLICATION_JSON)
            .expectBody()
            .jsonPath("$.dataHeader.success").isEqualTo(false)
            .jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006")
            .jsonPath("$.dataBody").isEmpty();

        assertThat(UPSTREAM_PATHS).as("하류에 닿지 않는다").isEmpty();
        assertThat(rateLimiter.calls).containsExactly("CART_WRITE:member:" + TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("허용 origin 의 429 에도 Access-Control-Allow-Origin 이 실린다 — 브라우저가 오류 본문을 읽을 수 있다")
    void deniedResponseCarriesCorsHeaders() {
        rateLimiter.deny = true;

        webTestClient.post().uri(CART_ITEMS)
            .header(HttpHeaders.AUTHORIZATION, BEARER + token())
            .header(HttpHeaders.ORIGIN, GatewayIntegrationTest.ALLOWED_ORIGIN)
            .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
            .exchange()
            .expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, GatewayIntegrationTest.ALLOWED_ORIGIN);
    }

    @Test
    @DisplayName("한도 안의 장바구니 쓰기는 하류로 간다")
    void allowedCartWriteIsRouted() {
        post(CART_ITEMS, BEARER + token()).expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(CART_ITEMS);
    }

    @Test
    @DisplayName("토큰 없는 장바구니 쓰기는 클라이언트 IP 의 HMAC 으로 세고, 한도를 넘으면 429 이며 하류에 닿지 않는다")
    void anonymousCartWriteIsCountedByClientIp() {
        rateLimiter.deny = true;

        webTestClient.post().uri(CART_ITEMS).contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
            .expectStatus().isEqualTo(429)
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");

        assertThat(rateLimiter.calls).containsExactly("CART_WRITE:ip:" + clientIpHasher.hash("127.0.0.1"));
        assertThat(UPSTREAM_PATHS).isEmpty();
    }

    @Test
    @DisplayName("신뢰 프록시가 없으면(기본) X-Forwarded-For 를 바꿔 보내도 같은 버킷이다 — 버킷을 우회할 수 없다")
    void spoofedForwardedForCannotEscapeBucket() {
        for (String spoofed : List.of("198.51.100.1", "198.51.100.2", "10.0.0.1, 198.51.100.3")) {
            webTestClient.post().uri(CART_ITEMS).header("X-Forwarded-For", spoofed)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isOk();
        }

        assertThat(rateLimiter.calls).hasSize(3).containsOnly("CART_WRITE:ip:" + clientIpHasher.hash("127.0.0.1"));
        assertThat(rateLimiter.calls).allSatisfy(call -> assertThat(call).doesNotContain("127.0.0.1").doesNotContain("198.51.100"));
    }

    @Test
    @DisplayName("주문서 미리보기와 주문 생성은 서로 다른 한도로 센다 — 미리보기 한도가 다 차도 주문 생성은 하류로 간다 (#158)")
    void orderQuoteIsCountedSeparatelyFromOrderWrite() {
        rateLimiter.deniedPolicy = RateLimitPolicy.ORDER_QUOTE;
        String token = token();

        post(ORDER_QUOTES, BEARER + token).expectStatus().isEqualTo(429)
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");
        post(ORDERS, BEARER + token).expectStatus().isOk();

        assertThat(rateLimiter.calls).containsExactly("ORDER_QUOTE:member:" + TestTokens.MEMBER_ID, "ORDER_WRITE:member:" + TestTokens.MEMBER_ID);
        assertThat(UPSTREAM_PATHS).as("미리보기는 끊기고 주문 생성만 하류에 닿는다").containsExactly(ORDERS);
    }

    @Test
    @DisplayName("주문 생성 한도가 다 차도 주문서 미리보기는 하류로 간다 — 미리보기가 주문 쓰기 버킷을 쓰지 않는다 (#158)")
    void orderWriteLimitDoesNotBlockQuote() {
        rateLimiter.deniedPolicy = RateLimitPolicy.ORDER_WRITE;

        post(ORDER_QUOTES, BEARER + token()).expectStatus().isOk();

        assertThat(rateLimiter.calls).containsExactly("ORDER_QUOTE:member:" + TestTokens.MEMBER_ID);
        assertThat(UPSTREAM_PATHS).containsExactly(ORDER_QUOTES);
    }

    @Test
    @DisplayName("장바구니 조회는 세지 않는다")
    void cartReadIsNotCounted() {
        rateLimiter.deny = true;

        webTestClient.get().uri("/api/v1/carts/me").header(HttpHeaders.AUTHORIZATION, BEARER + token()).exchange().expectStatus().isOk();

        assertThat(rateLimiter.calls).isEmpty();
    }

    @Test
    @DisplayName("제한기 장애면 통과시킨다 (fail-open)")
    void limiterFailureFailsOpen() {
        rateLimiter.fail = true;

        post(CART_ITEMS, BEARER + token()).expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(CART_ITEMS);
    }

    @Test
    void paymentPrepareAndConfirmShareMemberBucketAndRejectBeforeDownstream() {
        rateLimiter.deniedPolicy = RateLimitPolicy.PAYMENT_WRITE;
        String authorization = BEARER + token();
        for (String path : List.of("/api/v1/payments", "/api/v1/payments/confirm")) {
            post(path, authorization).expectStatus().isEqualTo(429)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "10")
                .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");
        }
        assertThat(rateLimiter.calls).containsExactly("PAYMENT_WRITE:member:" + TestTokens.MEMBER_ID, "PAYMENT_WRITE:member:" + TestTokens.MEMBER_ID);
        assertThat(UPSTREAM_PATHS).isEmpty();
        post(ORDERS, authorization).expectStatus().isOk();
    }

    @Test
    void paymentMembersHaveDistinctSubjectsAndPollingDoesNotCount() {
        post("/api/v1/payments", BEARER + token()).expectStatus().isOk();
        String otherToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID + 1, MemberRole.CUSTOMER).tokenValue();
        post("/api/v1/payments/confirm", BEARER + otherToken).expectStatus().isOk();
        webTestClient.get().uri("/api/v1/payments/1").header(HttpHeaders.AUTHORIZATION, BEARER + token()).exchange().expectStatus().isOk();
        assertThat(rateLimiter.calls).containsExactly("PAYMENT_WRITE:member:" + TestTokens.MEMBER_ID, "PAYMENT_WRITE:member:" + (TestTokens.MEMBER_ID + 1));
    }

    @Test
    void webhooksSkipPaymentBucketEvenForMemberAndEnabledClientIp() {
        rateLimiter.deny = true;
        for (String path : List.of("/api/v1/payments/webhooks", "/api/v1/payments/webhooks/toss")) {
            post(path, BEARER + token()).expectStatus().isOk();
            webTestClient.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isOk();
        }
        assertThat(rateLimiter.calls).isEmpty();
        assertThat(UPSTREAM_PATHS).hasSize(4);
    }

    @Test
    void paymentLimiterFailureKeepsExistingFailOpenPolicy() {
        rateLimiter.fail = true;
        post("/api/v1/payments/confirm", BEARER + token()).expectStatus().isOk();
        assertThat(UPSTREAM_PATHS).containsExactly("/api/v1/payments/confirm");
    }

    @Test
    void supportAuthenticationLimitAndStorageErrorsCannotBeCached() {
        String path = "/api/v1/support/conversations/123/messages";
        post(path, "Bearer invalid").expectStatus().isUnauthorized()
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(rateLimiter.calls).isEmpty();
        rateLimiter.deny = true;
        post(path, BEARER + token()).expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "3");
        rateLimiter.deny = false;
        rateLimiter.fail = true;
        post(path, BEARER + token()).expectStatus().isEqualTo(503)
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(UPSTREAM_PATHS).isEmpty();
    }

    @Test
    @DisplayName("비회원 자격 발급은 IP 버킷(support-guest-session)으로 세고, 초과 429 · 장애 503 모두 no-store 이며 하류에 닿지 않는다 (#470)")
    void guestSessionIssueIsCountedByClientIpAndFailsClosed() {
        String path = "/api/v1/support/guest-sessions";
        webTestClient.post().uri(path).exchange().expectStatus().isOk();
        assertThat(UPSTREAM_PATHS).containsExactly(path);
        assertThat(rateLimiter.calls).containsExactly("SUPPORT_GUEST_SESSION:ip:" + clientIpHasher.hash("127.0.0.1"));

        UPSTREAM_PATHS.clear();
        rateLimiter.deniedPolicy = RateLimitPolicy.SUPPORT_GUEST_SESSION;
        webTestClient.post().uri(path).exchange().expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "10")
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");
        webTestClient.post().uri("/api/v1/support/conversations").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
            .expectStatus().isOk();
        assertThat(UPSTREAM_PATHS).as("발급 버킷이 차도 다른 상담 POST 는 support-write 로 간다").containsExactly("/api/v1/support/conversations");

        UPSTREAM_PATHS.clear();
        rateLimiter.deniedPolicy = null;
        rateLimiter.fail = true;
        webTestClient.post().uri(path).exchange().expectStatus().isEqualTo(503)
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_002");
        assertThat(UPSTREAM_PATHS).isEmpty();
    }

    @Test
    @DisplayName("잘못된 bearer 의 발급 요청은 보안 체인이 401 로 끊어 세지 않는다")
    void guestSessionWithInvalidBearerIsRejectedBeforeCounting() {
        post("/api/v1/support/guest-sessions", "Bearer invalid").expectStatus().isUnauthorized()
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(rateLimiter.calls).isEmpty();
        assertThat(UPSTREAM_PATHS).isEmpty();
    }


    @ParameterizedTest
    @CsvSource({
        "POST, " + ADMIN_PAGES, "GET, " + ADMIN_PAGE, "PUT, " + ADMIN_PAGE,
        "GET, " + PAGE_VERSIONS, "GET, " + PAGE_VERSION, "GET, " + PAGE_PUBLICATIONS,
        "POST, " + PAGE_PUBLICATION, "POST, " + PAGE_RESTORATION,
        "POST, " + PAGE_IMAGE_UPLOADS, "POST, " + PAGE_IMAGE_UPLOAD_CONFIRM, "GET, " + PAGE_ASSET
    })
    @DisplayName("페이지 초안·이력·게시·복원·이미지 업로드·미리보기는 익명과 고객 토큰을 하류 전송·계수 전에 거절한다")
    void adminPageDraftsRejectAnonymousAndCustomer(String method, String path) {
        adminPageRequest(HttpMethod.valueOf(method), path, null, "{}")
            .expectStatus().isUnauthorized()
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("SECURITY_001");
        adminPageRequest(HttpMethod.valueOf(method), path, token(), "{}")
            .expectStatus().isForbidden()
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("SECURITY_005");

        assertThat(UPSTREAM_PATHS).isEmpty();
        assertThat(rateLimiter.calls).isEmpty();
    }

    @Test
    @DisplayName("관리자의 생성·편집·게시·복원은 같은 운영자 버킷을 쓰고 조회는 세지 않는다")
    void adminPageDraftWritesShareOperatorBucket() {
        String admin = operatorToken(MemberRole.ADMIN);
        adminPageRequest(HttpMethod.POST, ADMIN_PAGES, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.POST, PAGE_PUBLICATION, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.POST, PAGE_RESTORATION, admin, "{}").expectStatus().isOk();
        long otherOperatorId = TestTokens.MEMBER_ID + 1;
        String otherOperator = TestTokens.issuer(Instant.now()).issueAccessToken(otherOperatorId, MemberRole.OWNER).tokenValue();
        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, otherOperator, "{}").expectStatus().isOk();
        rateLimiter.deny = true;
        adminPageRequest(HttpMethod.GET, ADMIN_PAGE, operatorToken(MemberRole.OWNER), "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(ADMIN_PAGES, ADMIN_PAGE, PAGE_PUBLICATION, PAGE_RESTORATION, ADMIN_PAGE, ADMIN_PAGE);
        String bucket = "ADMIN_PAGE_DRAFT_WRITE:member:" + TestTokens.MEMBER_ID;
        assertThat(rateLimiter.calls).containsExactly(bucket, bucket, bucket, bucket, "ADMIN_PAGE_DRAFT_WRITE:member:" + otherOperatorId);
    }

    @ParameterizedTest
    @CsvSource({"POST, " + ADMIN_PAGES, "PUT, " + ADMIN_PAGE, "POST, " + PAGE_PUBLICATION, "POST, " + PAGE_RESTORATION})
    @DisplayName("페이지 초안 쓰기 한도 초과는 429와 Retry-After를 반환하고 하류에 닿지 않는다")
    void adminPageDraftWriteLimitStopsUpstream(String method, String path) {
        rateLimiter.deniedPolicy = RateLimitPolicy.ADMIN_PAGE_DRAFT_WRITE;

        adminPageRequest(HttpMethod.valueOf(method), path, operatorToken(MemberRole.ADMIN), "{}")
            .expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "5")
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");

        assertThat(UPSTREAM_PATHS).isEmpty();
        assertThat(rateLimiter.calls).containsExactly("ADMIN_PAGE_DRAFT_WRITE:member:" + TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("페이지 이력 목록과 본문 조회는 기존 운영자 JWT로 전달하고 쓰기 버킷에서 세지 않는다")
    void adminPageVersionReadsSkipWriteRateLimit() {
        rateLimiter.deny = true;
        String token = operatorToken(MemberRole.ADMIN);
        adminPageRequest(HttpMethod.GET, PAGE_VERSIONS, token, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.GET, PAGE_VERSION, token, "{}").expectStatus().isOk();

        adminPageRequest(HttpMethod.GET, PAGE_PUBLICATIONS, token, "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(PAGE_VERSIONS, PAGE_VERSION, PAGE_PUBLICATIONS);
        assertThat(rateLimiter.calls).isEmpty();
    }

    @Test
    @DisplayName("인증된 페이지 초안 쓰기는 제한 저장소 장애 시 기존 fail-open 정책을 따른다")
    void adminPageDraftWriteLimiterFailureKeepsExistingFailOpenPolicy() {
        rateLimiter.fail = true;

        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, operatorToken(MemberRole.ADMIN), "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(ADMIN_PAGE);
        assertThat(rateLimiter.calls).containsExactly("ADMIN_PAGE_DRAFT_WRITE:member:" + TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("관리자의 이미지 업로드 발급·확정은 운영자별 admin-page-image-upload 버킷으로 세고 초안 쓰기 버킷을 쓰지 않는다 (#75)")
    void adminPageImageUploadUsesSeparateOperatorBucket() {
        String admin = operatorToken(MemberRole.ADMIN);
        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOADS, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOAD_CONFIRM, admin, "{}").expectStatus().isOk();
        long otherOperatorId = TestTokens.MEMBER_ID + 1;
        String otherOperator = TestTokens.issuer(Instant.now()).issueAccessToken(otherOperatorId, MemberRole.OWNER).tokenValue();
        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOADS, otherOperator, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, admin, "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(PAGE_IMAGE_UPLOADS, PAGE_IMAGE_UPLOAD_CONFIRM, PAGE_IMAGE_UPLOADS, ADMIN_PAGE);
        String bucket = "ADMIN_PAGE_IMAGE_UPLOAD:member:" + TestTokens.MEMBER_ID;
        assertThat(rateLimiter.calls).containsExactly(
            bucket, bucket, "ADMIN_PAGE_IMAGE_UPLOAD:member:" + otherOperatorId, "ADMIN_PAGE_DRAFT_WRITE:member:" + TestTokens.MEMBER_ID);
    }

    @ParameterizedTest
    @CsvSource({"POST, " + PAGE_IMAGE_UPLOADS, "POST, " + PAGE_IMAGE_UPLOAD_CONFIRM})
    @DisplayName("이미지 업로드 한도 초과는 429 + GATEWAY_006 + Retry-After 이고 하류에 닿지 않으며, 초안 저장은 계속 하류로 간다 (#75)")
    void adminPageImageUploadLimitDoesNotStarveDraftWrites(String method, String path) {
        rateLimiter.deniedPolicy = RateLimitPolicy.ADMIN_PAGE_IMAGE_UPLOAD;
        String admin = operatorToken(MemberRole.ADMIN);

        adminPageRequest(HttpMethod.valueOf(method), path, admin, "{}")
            .expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "1")
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");
        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.POST, PAGE_PUBLICATION, admin, "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).as("업로드는 끊기고 초안 저장 · 게시만 하류에 닿는다").containsExactly(ADMIN_PAGE, PAGE_PUBLICATION);
    }

    @Test
    @DisplayName("초안 쓰기 한도가 다 차도 이미지 업로드 발급·확정은 하류로 간다 — 업로드가 초안 쓰기 버킷을 쓰지 않는다 (#75)")
    void adminPageDraftWriteLimitDoesNotBlockImageUpload() {
        rateLimiter.deniedPolicy = RateLimitPolicy.ADMIN_PAGE_DRAFT_WRITE;
        String admin = operatorToken(MemberRole.ADMIN);

        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOADS, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOAD_CONFIRM, admin, "{}").expectStatus().isOk();
        adminPageRequest(HttpMethod.PUT, ADMIN_PAGE, admin, "{}").expectStatus().isEqualTo(429);

        assertThat(UPSTREAM_PATHS).containsExactly(PAGE_IMAGE_UPLOADS, PAGE_IMAGE_UPLOAD_CONFIRM);
    }

    @Test
    @DisplayName("이미지 미리보기 GET은 하류로 가고 어떤 버킷에서도 세지 않는다 (#75)")
    void adminPageAssetPreviewIsNotCounted() {
        rateLimiter.deny = true;

        adminPageRequest(HttpMethod.GET, PAGE_ASSET, operatorToken(MemberRole.ADMIN), "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(PAGE_ASSET);
        assertThat(rateLimiter.calls).isEmpty();
    }

    @Test
    @DisplayName("이미지 업로드는 제한 저장소 장애 시 초안 쓰기와 같은 fail-open 을 따른다 (#75)")
    void adminPageImageUploadLimiterFailureFailsOpen() {
        rateLimiter.fail = true;

        adminPageRequest(HttpMethod.POST, PAGE_IMAGE_UPLOAD_CONFIRM, operatorToken(MemberRole.ADMIN), "{}").expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(PAGE_IMAGE_UPLOAD_CONFIRM);
        assertThat(rateLimiter.calls).containsExactly("ADMIN_PAGE_IMAGE_UPLOAD:member:" + TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("익명 페이지 게시본 GET은 원래 경로로 하류에 전달되고 어드민 쓰기로 계수하지 않는다")
    void anonymousPublicPageReadRoutesToUpstream() {
        webTestClient.get().uri(PUBLIC_PAGE).exchange().expectStatus().isOk();

        assertThat(UPSTREAM_PATHS).containsExactly(PUBLIC_PAGE);
        assertThat(rateLimiter.calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "GET, " + PUBLIC_PAGES, "GET, " + PUBLIC_PAGE + "/", "GET, " + PUBLIC_PAGE + "/versions/1",
        "POST, " + PUBLIC_PAGE, "PUT, " + PUBLIC_PAGE, "PATCH, " + PUBLIC_PAGE, "DELETE, " + PUBLIC_PAGE,
        "HEAD, " + PUBLIC_PAGE
    })
    @DisplayName("공개 페이지는 단건 GET만 하류로 전달한다")
    void otherPublicPageOperationsDoNotRoute(String method, String path) {
        var response = webTestClient.method(HttpMethod.valueOf(method)).uri(path).exchange()
            .expectStatus().isNotFound();
        if (!HttpMethod.HEAD.matches(method)) {
            response.expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_001");
        }

        assertThat(UPSTREAM_PATHS).isEmpty();
        assertThat(rateLimiter.calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "GET, " + ADMIN_PAGES, "PUT, " + ADMIN_PAGES, "POST, " + ADMIN_PAGE,
        "PATCH, " + ADMIN_PAGE, "DELETE, " + ADMIN_PAGE, "POST, " + ADMIN_PAGES + "/",
        "PUT, " + ADMIN_PAGE + "/", "GET, " + PAGE_PUBLICATION, "PUT, " + PAGE_PUBLICATION,
        "PUT, " + ADMIN_PAGE + "/restoration", "POST, " + PAGE_PUBLICATIONS, "GET, " + PAGE_RESTORATION,
        "POST, " + PAGE_VERSIONS, "PUT, " + PAGE_VERSION, "DELETE, " + PAGE_VERSION,
        "GET, " + PAGE_VERSION + "/restoration",
        "GET, " + PAGE_IMAGE_UPLOADS, "PUT, " + PAGE_IMAGE_UPLOADS, "DELETE, " + PAGE_IMAGE_UPLOADS,
        "GET, " + PAGE_IMAGE_UPLOAD_CONFIRM, "PUT, " + PAGE_IMAGE_UPLOAD_CONFIRM, "POST, " + PAGE_IMAGE_UPLOADS + "/",
        "POST, " + PAGE_ASSET, "PUT, " + PAGE_ASSET, "DELETE, " + PAGE_ASSET, "GET, " + PAGE_ASSET + "/"
    })
    @DisplayName("명시된 메서드와 경로만 열린다")
    void otherPageDraftOperationsDoNotRoute(String method, String path) {
        adminPageRequest(HttpMethod.valueOf(method), path, operatorToken(MemberRole.ADMIN), "{}")
            .expectStatus().isNotFound()
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_001");

        assertThat(UPSTREAM_PATHS).isEmpty();
        assertThat(rateLimiter.calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"POST, " + ADMIN_PAGES, "PUT, " + ADMIN_PAGE, "POST, " + PAGE_PUBLICATION, "POST, " + PAGE_RESTORATION})
    @DisplayName("초안 쓰기는 기존 2MB 요청 본문 상한을 적용한다")
    void adminPageDraftWritesUseExistingRequestBodyLimit(String method, String path) {
        String admin = operatorToken(MemberRole.ADMIN);
        HttpMethod writeMethod = HttpMethod.valueOf(method);
        String document = "x".repeat(2 * 1024 * 1024 - 2);

        adminPageRequest(writeMethod, path, admin, "\"" + document + "\"").expectStatus().isOk();
        adminPageRequest(writeMethod, path, admin, "\"" + document + "x\"")
            .expectStatus().isEqualTo(413)
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_007");

        assertThat(UPSTREAM_PATHS).containsExactly(path);
        assertThat(rateLimiter.calls).containsExactly("ADMIN_PAGE_DRAFT_WRITE:member:" + TestTokens.MEMBER_ID);
    }

    private static final String BEARER = "Bearer ";

    private WebTestClient.ResponseSpec adminPageRequest(HttpMethod method, String path, String token, String body) {
        WebTestClient.RequestBodySpec request = webTestClient.method(method).uri(path);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, BEARER + token);
        }
        if (HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method)) {
            return request.contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
        }
        return request.exchange();
    }

    private static String operatorToken(MemberRole role) {
        return TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private WebTestClient.ResponseSpec post(String path, String authorization) {
        return webTestClient.post().uri(path)
            .header(HttpHeaders.AUTHORIZATION, authorization)
            .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
            .exchange();
    }

    private static String token() {
        return TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.CUSTOMER).tokenValue();
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                UPSTREAM_PATHS.add(exchange.getRequestURI().getRawPath());
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubConfig {

        @Bean
        @Primary
        StubBucketRateLimiter stubBucketRateLimiter() {
            return new StubBucketRateLimiter();
        }

        /** 실제 Redis 가 없으므로 차단 목록은 항상 비어 있다고 답한다 (차단 목록 동작은 GatewaySecurityTest 가 본다). */
        @Bean
        @Primary
        AccessTokenRevocationChecker emptyRevocationChecker() {
            return jti -> Mono.just(false);
        }
    }

    static final class StubBucketRateLimiter implements BucketRateLimiter {

        private final Queue<String> calls = new ConcurrentLinkedQueue<>();
        private volatile boolean deny;
        private volatile boolean fail;
        /** 이 정책의 버킷만 비었다고 답한다 — 정책마다 버킷이 따로인지 볼 때 쓴다. */
        private volatile RateLimitPolicy deniedPolicy;

        @Override
        public Mono<Boolean> tryAcquire(RateLimitPolicy policy, RateLimitSubject subject) {
            calls.add(policy + ":" + subject.value());
            if (fail) {
                return Mono.error(new IllegalStateException("simulated outage"));
            }
            return Mono.just(!deny && policy != deniedPolicy);
        }

        void reset() {
            calls.clear();
            deny = false;
            fail = false;
            deniedPolicy = null;
        }
    }
}
