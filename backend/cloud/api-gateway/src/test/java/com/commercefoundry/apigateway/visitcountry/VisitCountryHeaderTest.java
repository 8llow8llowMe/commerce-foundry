package com.commercefoundry.apigateway.visitcountry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.ratelimit.ClientSubjectHeaderFilter;
import com.commercefoundry.apigateway.ratelimit.UpstreamHeaderRecorder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * 하류 헤더 계약 {@code X-Visit-Country} 를 실제 서버 · 보안 체인 · 라우팅(Netty)과 합성 MMDB 로 본다 ({@code security-guide.md} §7-3, #226).
 *
 * <p>테스트 클라이언트의 주소({@code 127.0.0.1})를 신뢰 프록시로 두어, {@code X-Forwarded-For} 로 BFF 뒤의 방문자를 흉내 낸다.
 * 끈 기본값 · 신뢰하지 않는 피어는 {@link VisitCountryHeaderDisabledTest} · {@link VisitCountryUntrustedPeerTest} 가 본다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = {
    GatewayIntegrationTest.CLIENT_IP_ENABLED, GatewayIntegrationTest.CLIENT_IP_HASH_KEY, "gateway.client-ip.trusted-proxies=127.0.0.1",
    "gateway.visit-country.enabled=true", "gateway.dev-routes.enabled=true",
    // 우리 로그를 모두 켜고도 주소 · 국가가 없는지 본다
    "logging.level.com.commercefoundry=DEBUG"
})
@Import(VisitCountryTestConfig.class)
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitCountryHeaderTest {

    static final String EVENTS = "/api/v1/analytics/events";
    static final String VISITOR = "198.51.100.7";
    /** 빈칸 · 줄바꿈 · 한글 · 이스케이프가 섞인 본문 — 다시 직렬화하면 바이트가 달라진다. */
    static final String LANDING = "{ \"type\":\"PAGE_VIEW\",\n  \"eventId\":\"5aa7e291-a1bb-47f4-9d9a-2fbb162268c9\", \"page\" : \"HOME\",\"landing\":true,"
        + "\"memo\":\"한복 \\u002f\", \"consent\":true }\n";
    private static final List<String> FORGED = List.of(
        "x-visit-country: ZW", "X-VISIT-COUNTRY: ZM", "X-Visit-Country: ZA", "X-Visit-Country: YE");

    private static final UpstreamHeaderRecorder UPSTREAM = new UpstreamHeaderRecorder();

    @TempDir
    private static Path directory;

    @Autowired
    private WebTestClient webTestClient;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        UPSTREAM.register(registry);
        UPSTREAM.registerService(registry, "operations-service");
        Path file = directory.resolve("country.mmdb");
        // 192.0.2.0/24 는 ISO 목록 밖 값이다. 사설 · 공유 대역에도 데이터를 넣어, 거르는 것이 데이터가 아니라 필터임을 본다
        SyntheticMmdb.dualStack(Instant.now())
            .country("198.51.100.0/24", "KR").country("203.0.113.0/24", "US").country("2001:db8:1::/48", "JP").country("192.0.2.0/24", "XX")
            .country("10.0.0.0/8", "KR").country("100.64.0.0/10", "KR").country("192.168.0.0/16", "KR").country("fc00::/7", "KR")
            .writeTo(file);
        registry.add("gateway.visit-country.database-path", file::toString);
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

    @ParameterizedTest
    @CsvSource({
        "198.51.100.7, KR", "'203.0.113.9, 198.51.100.7', KR", "203.0.113.9, US", "2001:db8:1::7, JP", "::ffff:198.51.100.7, KR"
    })
    @DisplayName("동의한 유입이면 방문자 국가 헤더가 정확히 한 개 닿고 본문 바이트는 그대로다")
    void eligibleLandingCarriesOneCountry(String forwardedFor, String expected) {
        post(forwardedFor, MediaType.APPLICATION_JSON_VALUE, LANDING);

        assertThat(country()).containsExactly(expected);
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(LANDING.getBytes(StandardCharsets.UTF_8));
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(1);
    }

    @Test
    @DisplayName("beacon(text/plain)으로 보낸 유입도 같다")
    void beaconLandingCarriesCountry() {
        post(VISITOR, "text/plain;charset=UTF-8", LANDING);

        assertThat(country()).containsExactly("KR");
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(LANDING.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("chunked 로 나눠 보낸 본문도 같은 바이트로 이어 붙어 닿는다")
    void chunkedLandingKeepsBytes() {
        byte[] body = LANDING.getBytes(StandardCharsets.UTF_8);

        String status = UpstreamHeaderRecorder.raw(port, "POST", EVENTS,
            List.of("X-Forwarded-For: " + VISITOR, "Content-Type: application/json", "Transfer-Encoding: chunked"), chunked(body, 7));

        assertThat(status).contains(" 200 ");
        assertThat(country()).containsExactly("KR");
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(body);
        assertThat(UPSTREAM.onlyRequestHeader("Content-Length")).containsExactly(String.valueOf(body.length));
    }

    @Test
    @DisplayName("수집 라우트: 외부가 보낸 X-Visit-Country 는 대소문자 · 개수와 무관하게 지우고 게이트웨이 값 한 개만 닿는다")
    void forgedHeadersAreReplacedOnAnalyticsRoute() {
        assertThat(rawPost(EVENTS, LANDING, VISITOR)).contains(" 200 ");

        assertThat(country()).containsExactly("KR");
    }

    @Test
    @DisplayName("수집 라우트: 적격이 아니면 외부가 보낸 값만 지우고 싣지 않는다")
    void forgedHeadersAreRemovedForIneligibleEvent() {
        assertThat(rawPost(EVENTS, LANDING.replace("\"consent\":true", "\"consent\":false"), VISITOR)).contains(" 200 ");

        assertThat(country()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/products/1", "/health/product-service"})
    @DisplayName("다른 라우트(일반 조회 · dev 헬스): 외부가 보낸 값을 모두 지우고 싣지 않는다")
    void forgedHeadersAreRemovedOnOtherGetRoutes(String path) {
        List<String> headers = new ArrayList<>(FORGED);
        headers.add("X-Forwarded-For: " + VISITOR);

        assertThat(UpstreamHeaderRecorder.rawGet(port, path, headers)).contains(" 200 ");

        assertThat(country()).isEmpty();
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @Test
    @DisplayName("다른 쓰기 라우트: 같은 본문을 보내도 외부가 보낸 값만 지우고 조회하지 않는다")
    void forgedHeadersAreRemovedOnOtherWriteRoute() {
        assertThat(rawPost("/api/v1/carts/me/items", LANDING, VISITOR)).contains(" 200 ");

        assertThat(country()).isEmpty();
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(LANDING.getBytes(StandardCharsets.UTF_8));
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"type\":\"PAGE_VIEW\",\"page\":\"HOME\",\"landing\":true,\"consent\":false}", "{\"type\":\"PAGE_VIEW\",\"page\":\"HOME\",\"landing\":false,\"consent\":true}",
        "{\"type\":\"PRODUCT_VIEW\",\"productId\":\"42\",\"consent\":true}", "{\"type\":\"DWELL\",\"page\":\"HOME\",\"seconds\":42,\"consent\":true}", "{broken"
    })
    @DisplayName("미동의 · 비유입 · 상품 조회 · 체류 · 형식 위반은 한 번도 조회하지 않고 본문 그대로 하류가 판정한다")
    void ineligibleEventsAreNotLookedUp(String body) {
        post(VISITOR, MediaType.APPLICATION_JSON_VALUE, body);

        assertThat(country()).isEmpty();
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "10.1.2.3", "172.16.0.7", "192.168.0.7", "100.64.0.7", "100.127.255.254", "127.0.0.2", "169.254.0.7", "224.0.0.7", "0.0.0.0",
        "fc00::7", "fd12:3456::7", "fe80::7", "fec0::7", "ff02::7", "::1", "::", "unknown", ""
    })
    @DisplayName("사설 · 통신사 공유 · 고유 로컬 등 공인이 아닌 주소와 확인하지 못한 주소는 조회하지 않는다")
    void nonPublicVisitorIsNotLookedUp(String forwardedFor) {
        post(forwardedFor, MediaType.APPLICATION_JSON_VALUE, LANDING);

        assertThat(country()).isEmpty();
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.114.1", "192.0.2.7", "2001:db8:2::7"})
    @DisplayName("데이터에 없거나 ISO 목록 밖 코드면 헤더 없이 보낸다")
    void unknownOrNonIsoCountryIsNotForwarded(String forwardedFor) {
        post(forwardedFor, MediaType.APPLICATION_JSON_VALUE, LANDING);

        assertThat(country()).isEmpty();
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(1);
    }

    @Test
    @DisplayName("조회가 예외로 끝나도 수집 요청은 헤더 없이 그대로 닿고, 예외 메시지의 주소는 로그에 남지 않는다")
    void lookupFailureStillForwards(CapturedOutput output) {
        VisitCountryTestConfig.FAIL_LOOKUP.set(true);

        post(VISITOR, MediaType.APPLICATION_JSON_VALUE, LANDING);

        assertThat(country()).isEmpty();
        assertThat(UPSTREAM.onlyRequestBody()).isEqualTo(LANDING.getBytes(StandardCharsets.UTF_8));
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(1);
        assertThat(output).contains("visit country skipped. reason=IllegalStateException").doesNotContain(VISITOR);
    }

    @Test
    @DisplayName("요청 제한에 걸린 요청(429)은 조회하지 않고 하류에도 닿지 않는다")
    void rateLimitedRequestIsNotLookedUp() {
        VisitCountryTestConfig.DENY.set(true);

        webTestClient.post().uri(EVENTS).header("X-Forwarded-For", VISITOR).contentType(MediaType.APPLICATION_JSON).bodyValue(LANDING)
            .exchange()
            .expectStatus().isEqualTo(429);

        assertThat(UPSTREAM.requestCount()).isZero();
        assertThat(VisitCountryTestConfig.LOOKUPS).hasValue(0);
    }

    @Test
    @DisplayName("하류 헤더 · 본문과 로그에 방문자 주소가 없고, 로그에는 판정한 국가 코드도 없다")
    void visitorAddressNeverLeavesGateway(CapturedOutput output) {
        post(VISITOR, MediaType.APPLICATION_JSON_VALUE, LANDING);

        assertThat(country()).containsExactly("KR");
        assertThat(UPSTREAM.onlyRequestHeader(ClientSubjectHeaderFilter.HEADER)).as("요청 제한의 HMAC 은 그대로다").hasSize(1);
        assertThat(UPSTREAM.onlyRequestHeaders().toString()).doesNotContain(VISITOR);
        assertThat(new String(UPSTREAM.onlyRequestBody(), StandardCharsets.UTF_8)).doesNotContain(VISITOR);
        assertThat(output.getAll()).doesNotContain(VISITOR).doesNotContainPattern("\\bKR\\b");
    }

    private void post(String forwardedFor, String contentType, String body) {
        webTestClient.post().uri(EVENTS)
            .header("X-Forwarded-For", forwardedFor)
            .contentType(MediaType.parseMediaType(contentType))
            .bodyValue(body.getBytes(StandardCharsets.UTF_8))
            .exchange()
            .expectStatus().isOk();
    }

    /** 위조 헤더를 대소문자 · 중복 그대로 실어 보낸다. */
    private String rawPost(String path, String body, String forwardedFor) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        List<String> headers = new ArrayList<>(FORGED);
        headers.addAll(List.of("X-Forwarded-For: " + forwardedFor, "Content-Type: application/json", "Content-Length: " + bytes.length));
        return UpstreamHeaderRecorder.raw(port, "POST", path, headers, bytes);
    }

    private static List<String> country() {
        return UPSTREAM.onlyRequestHeader(VisitCountryHeaderFilter.HEADER);
    }

    private static byte[] chunked(byte[] body, int chunkSize) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int offset = 0; offset < body.length; offset += chunkSize) {
            int size = Math.min(chunkSize, body.length - offset);
            out.writeBytes((Integer.toHexString(size) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body, offset, size);
            out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        out.writeBytes("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }
}
