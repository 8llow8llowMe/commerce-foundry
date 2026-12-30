package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.token.revocation.RevokedAccessTokenKeys;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Linux Docker 호스트의 루프백에서 Redis 7.4 Sentinel 전환을 검증한다.
 *
 * <p>{@code backend/}에서 아래 명령으로 실행한다. 환경 변수를 바꾸기 전의 건너뜀 결과가 재사용되지 않게 테스트 결과를 지우고 빌드 캐시를 끈다.
 * <pre>
 * CF_TEST_REDIS_SENTINEL=true ./gradlew :service:auth-service:cleanTest :service:auth-service:test \
 *   --tests '*AuthSentinelFailoverIntegrationTest' --no-build-cache
 * </pre>
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:auth-sentinel-failover;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS auth",
    "auth.customer-password-reset.smtp-host=127.0.0.1"
})
@ActiveProfiles({"test", "redis-sentinel"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext
@Testcontainers
@EnabledIfEnvironmentVariable(named = "CF_TEST_REDIS_SENTINEL", matches = "true")
@EnabledWithDockerOrOnCi
class AuthSentinelFailoverIntegrationTest {

    private static final String HOST = "127.0.0.1";
    private static final String MASTER_NAME = "auth-fixture-master";
    private static final String DATA_PASSWORD = "fixture-only-data-password";
    private static final String SENTINEL_PASSWORD = "fixture-only-sentinel-password";
    private static final String EMAIL = "sentinel-member@example.com";
    private static final String PASSWORD = "sentinel-fixture-password";
    private static final long MEMBER_ID = 1901L;
    private static final String REPLICATION_MARKER = "auth:sentinel-failover-test:login-replicated";
    private static final String RECOVERY_MARKER = "auth:sentinel-failover-test:client-recovered";
    private static final String MARKER_VALUE = "ready";
    private static final Duration MARKER_TTL = Duration.ofMinutes(2);

    private static final Ports PORTS = reservePorts();

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
        .withNetworkMode("host")
        .withCommand("sh", "-c", """
            set -eu
            redis-server --bind 127.0.0.1 --port %1$d --requirepass %4$s --masterauth %4$s --save '' --appendonly no --daemonize yes
            redis-server --bind 127.0.0.1 --port %2$d --requirepass %4$s --masterauth %4$s --save '' --appendonly no \
              --replicaof 127.0.0.1 %1$d --daemonize yes
            cat >/tmp/auth-fixture-sentinel.conf <<'CONF'
            bind 127.0.0.1
            port %3$d
            requirepass %5$s
            sentinel monitor %6$s 127.0.0.1 %1$d 1
            sentinel auth-pass %6$s %4$s
            sentinel down-after-milliseconds %6$s 1000
            sentinel failover-timeout %6$s 10000
            CONF
            exec redis-server /tmp/auth-fixture-sentinel.conf --sentinel
            """.formatted(PORTS.master(), PORTS.replica(), PORTS.sentinel(), DATA_PASSWORD, SENTINEL_PASSWORD, MASTER_NAME))
        .waitingFor(Wait.forLogMessage(".*\\+monitor master " + MASTER_NAME + ".*\\n", 1))
        .withStartupTimeout(Duration.ofSeconds(45));

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> HOST);
        registry.add("spring.data.redis.port", PORTS::master);
        registry.add("spring.data.redis.username", () -> "");
        registry.add("spring.data.redis.password", () -> DATA_PASSWORD);
        registry.add("spring.data.redis.sentinel.master", () -> MASTER_NAME);
        registry.add("spring.data.redis.sentinel.nodes", () -> HOST + ":" + PORTS.sentinel());
        registry.add("spring.data.redis.sentinel.username", () -> "");
        registry.add("spring.data.redis.sentinel.password", () -> SENTINEL_PASSWORD);
    }

    @Autowired private MockMvcTester mvc;
    @Autowired private StringRedisTemplate redis;
    @Autowired private MemberRepositoryPort members;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtDecoder jwtDecoder;

    @Test
    @DisplayName("Sentinel 전환 전후의 로그인에서 토큰을 회전하고 승격된 Redis에 로그아웃을 반영한다")
    void tokenFlowSurvivesSentinelPromotion() throws IOException {
        await("Redis replica link").atMost(Duration.ofSeconds(45))
            .until(() -> dataCommand(PORTS.replica(), "INFO", "replication").contains("master_link_status:up"));
        await("Sentinel discovers the replica").atMost(Duration.ofSeconds(45))
            .until(() -> sentinelCommand("REPLICAS").contains(HOST + ":" + PORTS.replica()));

        members.save(Member.signUp(MEMBER_ID, EMAIL, passwordEncoder.encode(PASSWORD), "Sentinel Test Member", null));
        String beforePromotion = login("login before promotion");

        // The replica receives the marker after it receives all earlier writes, including the login's refresh family.
        redis.opsForValue().set(REPLICATION_MARKER, MARKER_VALUE, MARKER_TTL);
        await("pre-promotion login writes reach the replica").atMost(Duration.ofSeconds(45))
            .until(() -> MARKER_VALUE.equals(dataCommand(PORTS.replica(), "GET", REPLICATION_MARKER)));

        assertThat(sentinelCommand("FAILOVER")).as("Sentinel accepts manual failover").isEqualTo("OK");
        await("Sentinel reports the promoted replica as master").atMost(Duration.ofSeconds(45))
            .until(() -> sentinelCommand("GET-MASTER-ADDR-BY-NAME").equals(HOST + "\n" + PORTS.replica()));
        await("old Redis master has become a replica").atMost(Duration.ofSeconds(45))
            .until(() -> dataCommand(PORTS.master(), "ROLE").startsWith("slave\n"));

        await("auth-service Redis client writes to the promoted master").atMost(Duration.ofSeconds(45))
            .until(this::canWriteToPromotedMaster);

        reissueAndLogout(beforePromotion, "session opened before promotion");
        String afterPromotion = login("login after promotion");
        reissueAndLogout(afterPromotion, "session opened after promotion");
    }

    private String login(String stage) throws IOException {
        MvcTestResult result = mvc.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"email":"%s","password":"%s"}
                """.formatted(EMAIL, PASSWORD))
            .exchange();

        assertStatus(result, HttpStatus.OK, stage);
        return responseField(result, "$.dataBody.refreshToken");
    }

    private void reissueAndLogout(String originalRefresh, String stage) throws IOException {
        MvcTestResult reissued = reissue(originalRefresh);
        assertStatus(reissued, HttpStatus.OK, stage + " reissue");
        String access = responseField(reissued, "$.dataBody.accessToken");
        String rotatedRefresh = responseField(reissued, "$.dataBody.refreshToken");
        assertThat(rotatedRefresh.equals(originalRefresh)).as("%s returned a different refresh token", stage).isFalse();

        MvcTestResult me = mvc.get().uri("/api/v1/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access).exchange();
        assertStatus(me, HttpStatus.OK, stage + " member lookup with reissued access token");
        assertThat(responseField(me, "$.dataBody.memberId")).as("%s resolved the member", stage).isEqualTo(Long.toString(MEMBER_ID));

        String revocationKey = RevokedAccessTokenKeys.of(jwtDecoder.decode(access).getId()).value();
        assertThat(dataCommand(PORTS.replica(), "EXISTS", revocationKey)).as("%s JTI absent before logout", stage).isEqualTo("0");

        MvcTestResult logout = mvc.post().uri("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
            .contentType(MediaType.APPLICATION_JSON).content(refreshBody(rotatedRefresh)).exchange();
        assertStatus(logout, HttpStatus.OK, stage + " logout");

        assertThat(dataCommand(PORTS.replica(), "EXISTS", revocationKey)).as("%s JTI revoked on the promoted master", stage).isEqualTo("1");
        assertRefreshRejected(rotatedRefresh, stage + " logged-out refresh token");
        assertRefreshRejected(originalRefresh, stage + " pre-rotation refresh token");
    }

    private void assertRefreshRejected(String refresh, String stage) throws IOException {
        MvcTestResult rejected = reissue(refresh);
        assertStatus(rejected, HttpStatus.UNAUTHORIZED, stage);
        assertThat(responseField(rejected, "$.dataHeader.resultCode")).as(stage).isEqualTo("AUTH_011");
    }

    private MvcTestResult reissue(String refresh) {
        return mvc.post().uri("/api/v1/auth/token/reissue").contentType(MediaType.APPLICATION_JSON)
            .content(refreshBody(refresh)).exchange();
    }

    private static String refreshBody(String refresh) {
        return """
            {"refreshToken":"%s"}
            """.formatted(refresh);
    }

    private static void assertStatus(MvcTestResult result, HttpStatus status, String stage) {
        assertThat(result.getResponse().getStatus()).as(stage).isEqualTo(status.value());
    }

    private static String responseField(MvcTestResult result, String path) throws IOException {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
    }

    private boolean canWriteToPromotedMaster() {
        try {
            redis.opsForValue().set(RECOVERY_MARKER, MARKER_VALUE, MARKER_TTL);
        } catch (DataAccessException unavailable) {
            return false;
        }
        return MARKER_VALUE.equals(dataCommand(PORTS.replica(), "GET", RECOVERY_MARKER));
    }

    private static String dataCommand(int port, String... command) {
        return redisCli(port, DATA_PASSWORD, List.of(command));
    }

    private static String sentinelCommand(String command) {
        return redisCli(PORTS.sentinel(), SENTINEL_PASSWORD, List.of("SENTINEL", command, MASTER_NAME));
    }

    private static String redisCli(int port, String password, List<String> args) {
        var command = new ArrayList<>(List.of("redis-cli", "--raw", "-e", "-h", HOST, "-p", Integer.toString(port), "--no-auth-warning", "-a", password));
        command.addAll(args);
        try {
            var result = REDIS.execInContainer(command.toArray(String[]::new));
            assertThat(result.getExitCode()).as("Redis fixture command %s on port %s", args.getFirst(), port).isZero();
            return result.getStdout().strip();
        } catch (IOException e) {
            throw new AssertionError("Could not execute Redis fixture command " + args.getFirst(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted during Redis fixture command " + args.getFirst(), e);
        }
    }

    private static Ports reservePorts() {
        try {
            InetAddress loopback = InetAddress.getByName(HOST);
            try (var master = new ServerSocket(0, 1, loopback);
                 var replica = new ServerSocket(0, 1, loopback);
                 var sentinel = new ServerSocket(0, 1, loopback)) {
                return new Ports(master.getLocalPort(), replica.getLocalPort(), sentinel.getLocalPort());
            }
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private record Ports(int master, int replica, int sentinel) {
    }
}
