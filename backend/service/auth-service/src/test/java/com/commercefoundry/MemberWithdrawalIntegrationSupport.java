package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;

import com.commercefoundry.domainlayer.member.application.port.out.MemberAgreementRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialProviderPort;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.AdjustableClock;
import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 탈퇴를 켠 auth 를 실제 PostgreSQL · Redis 로 띄워 HTTP 로 부르는 시험의 바탕. 소셜 제공자와 order 관측만 가짜다.
 * 이 클래스를 잇는 시험은 컨텍스트 하나를 같이 쓰므로 컨테이너도 시험 클래스마다 내리지 않는다 — 시험마다 회원을 새로 만들어 서로 섞이지 않는다.
 */
@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "auth.withdrawal.enabled=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(MemberWithdrawalIntegrationSupport.ClockConfig.class)
abstract class MemberWithdrawalIntegrationSupport {

    static final String PASSWORD = "withdrawal-fixture-1";
    static final String WITHDRAWAL = "/api/v1/members/me/withdrawal";
    private static final String REDIS_PASSWORD = "withdrawal-command-test-only";
    private static final String KAKAO = "/api/v1/auth/oauth/kakao";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = startPostgres();

    static final GenericContainer<?> REDIS = startRedis();

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
    }

    @Autowired MockMvcTester mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdjustableClock clock;
    @Autowired SnowflakeIdGenerator ids;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired SocialIdentityRepositoryPort identities;
    @Autowired MemberAgreementRepositoryPort agreements;
    @MockitoSpyBean MemberRepositoryPort members;
    @MockitoSpyBean RefreshTokenStorePort refreshTokens;
    @MockitoSpyBean MemberWithdrawnEventPort withdrawnEvents;
    @MockitoBean MemberOrderObservationPort orders;
    @MockitoBean SocialProviderPort provider;

    @BeforeEach
    void noOrders() {
        given(orders.observe(anyLong())).willReturn(observation(null));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private static PostgreSQLContainer startPostgres() {
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/auth-schema.sql");
        postgres.start();
        return postgres;
    }

    private static GenericContainer<?> startRedis() {
        GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379).withCommand("redis-server", "--requirepass", REDIS_PASSWORD);
        redis.start();
        return redis;
    }

    /** 한 주문만 {@code status} 인 관측. null 이면 주문이 없다. */
    static MemberOrderObservationQueryResult observation(ObservedOrderStatus status) {
        return new MemberOrderObservationQueryResult(Instant.now(),
            Arrays.stream(ObservedOrderStatus.values()).map(each -> new OrderStatusCount(each.name(), each == status ? 1 : 0)).toList(), List.of());
    }

    /** 전화 · kakao 연결 · 배송지 하나 · 마케팅 동의 이력을 가진 비밀번호 회원. */
    Member registerPasswordCustomer() {
        long id = ids.generateId();
        Member member = members.save(Member.signUp(id, "withdrawal-" + UUID.randomUUID() + "@example.com", passwordEncoder.encode(PASSWORD), "홍길동", "010-1234-5678"));
        identities.append(ids.generateId(), id, SocialProvider.KAKAO, subject(id));
        agreements.appendAll(List.of(new MemberAgreement(ids.generateId(), id, AgreementType.MARKETING, true, "marketing-test")));
        assertThat(addAddress(login(member))).hasStatus2xxSuccessful();
        return member;
    }

    static String subject(long memberId) {
        return "withdrawal-subject-" + memberId;
    }

    Session login(Member member) {
        return Session.of(attemptLogin(member.email()));
    }

    MvcTestResult attemptLogin(String email) {
        return post("/api/v1/auth/login", null, "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD));
    }

    MvcTestResult reissue(String refreshToken) {
        return post("/api/v1/auth/token/reissue", null, "{\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    MvcTestResult withdrawWithPassword(Session session) {
        return post(WITHDRAWAL, session, "{\"currentPassword\":\"%s\",\"refreshToken\":\"%s\"}".formatted(PASSWORD, session.refreshToken()));
    }

    MvcTestResult withdrawWithRecentLogin(Session session) {
        return post(WITHDRAWAL, session, "{\"refreshToken\":\"%s\"}".formatted(session.refreshToken()));
    }

    MvcTestResult addAddress(Session session) {
        return post("/api/v1/members/me/shipping-addresses", session, """
            {"label":"집","recipientName":"홍길동","recipientPhone":"010-1234-5678","countryCode":"KR","postalCode":"06236",\
            "addressLine1":"서울특별시 강남구 테헤란로 123"}""");
    }

    /** 연결이 없으면 새로 가입한다. */
    MvcTestResult socialLogin(String subject) {
        OAuthProof proof = OAuthProof.of(mvc.get().uri(KAKAO + "/authorize-url").exchange());
        String code = "code-" + UUID.randomUUID();
        given(provider.authenticate(SocialProvider.KAKAO, code, proof.state())).willReturn(new SocialProfile(SocialProvider.KAKAO, subject, subject + "@example.com", true, null));
        return post(KAKAO + "/login", null, proof.body(code, ",\"agreements\":{\"termsOfService\":true,\"privacyPolicy\":true,\"marketing\":false}"));
    }

    MvcTestResult post(String path, Session session, String body) {
        return send(mvc.post().uri(path), session, body);
    }

    MvcTestResult send(MockMvcTester.MockMvcRequestBuilder request, Session session, String body) {
        if (session != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken());
        }
        return request.contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    Map<String, Object> memberRow(long memberId) {
        return jdbc.queryForMap("select * from auth.member where id = ?", memberId);
    }

    long rows(String table, long memberId) {
        return jdbc.queryForObject("select count(*) from auth." + table + " where member_id = ?", Long.class, memberId);
    }

    List<String> events(long memberId) {
        return jdbc.queryForList("select event_type from auth.outbox where aggregate_id = ?", String.class, String.valueOf(memberId));
    }

    /** 회원과 딸린 행 전부. 거절된 탈퇴 앞뒤가 같은지 본다. */
    Map<String, List<Map<String, Object>>> everythingOf(long memberId) {
        return Map.of(
            "member", jdbc.queryForList("select * from auth.member where id = ?", memberId),
            "identity", jdbc.queryForList("select * from auth.social_identity where member_id = ? order by id", memberId),
            "address", jdbc.queryForList("select * from auth.shipping_address where member_id = ? order by id", memberId),
            "agreement", jdbc.queryForList("select * from auth.member_agreement where member_id = ? order by id", memberId),
            "outbox", jdbc.queryForList("select * from auth.outbox where aggregate_id = ? order by id", String.valueOf(memberId)));
    }

    /** 익명화됐고 연결 · 배송지가 없고 탈퇴 이벤트가 하나다. */
    void assertWithdrawn(long memberId) {
        Map<String, Object> row = memberRow(memberId);
        assertThat(row.get("withdrawn_at")).isNotNull();
        assertThat(row.get("email")).isEqualTo(Member.withdrawnEmail(memberId));
        assertThat(row.get("name")).isEqualTo("탈퇴한 회원");
        assertThat(row.get("phone")).isNull();
        assertThat(row.get("password_hash")).isEqualTo("!withdrawn");
        assertThat(rows("social_identity", memberId)).isZero();
        assertThat(rows("shipping_address", memberId)).isZero();
        assertThat(events(memberId)).filteredOn("member-withdrawn"::equals).hasSize(1);
    }

    static void assertRejected(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    static String field(MvcTestResult result, String name) {
        assertThat(result).hasStatus2xxSuccessful();
        try {
            return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.dataBody." + name);
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    record Session(String accessToken, String refreshToken) {

        static Session of(MvcTestResult issued) {
            return new Session(field(issued, "accessToken"), field(issued, "refreshToken"));
        }
    }

    record OAuthProof(String state, String verifier) {

        static OAuthProof of(MvcTestResult authorized) {
            return new OAuthProof(field(authorized, "state"), field(authorized, "verifier"));
        }

        String body(String code, String more) {
            return "{\"code\":\"%s\",\"state\":\"%s\",\"verifier\":\"%s\"%s}".formatted(code, state, verifier, more);
        }
    }

    /** 로그인 시각과 최근 로그인 창의 시계만 옮긴다. access 토큰의 발급 · 검증은 실제 시계라 영향이 없다. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {

        @Bean
        @Primary
        AdjustableClock adjustableClock() {
            return new AdjustableClock();
        }
    }
}
