package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialProviderPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenSession;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
class WithdrawnMemberAuthLifecycleIntegrationTest {

    private static final String PASSWORD = "withdrawal-fixture-password";
    private static final String REDIS_PASSWORD = "withdrawal-flow-test-only";
    private static final String SOCIAL_ACCOUNTS = "/api/v1/members/me/social-accounts";
    private static final String WITHDRAWAL = "/api/v1/members/me/withdrawal";
    private static final String KAKAO_LOGIN = "/api/v1/auth/oauth/kakao";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/auth-schema.sql");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
        .withExposedPorts(6379)
        .withCommand("redis-server", "--requirepass", REDIS_PASSWORD);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
    }

    @Autowired
    private MockMvcTester mvc;
    @Autowired
    private MemberRepositoryPort members;
    @Autowired
    private RefreshTokenStorePort refreshTokens;
    @Autowired
    private SocialIdentityRepositoryPort identities;
    @Autowired
    private OpaqueTokenGenerator opaqueTokens;
    @Autowired
    private SnowflakeIdGenerator ids;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @MockitoBean
    private SocialProviderPort provider;
    @MockitoBean
    private MemberOrderObservationPort orders;

    @Test
    @DisplayName("탈퇴한 고객은 비밀번호 로그인이 거절되고 첫 재발급 거절로 기존 refresh family 전체가 폐기된다")
    void withdrawnCustomerCannotLogInOrRefresh() throws Exception {
        Member customer = saveCustomer();
        Member otherCustomer = saveCustomer();

        String originalToken = issuedRefreshToken(login(customer));
        String rotatedToken = issuedRefreshToken(reissue(originalToken));
        assertThat(rotatedToken).isNotEqualTo(originalToken);
        RefreshTokenSession originalSession = session(originalToken).orElseThrow();
        assertThat(originalSession.memberId()).isEqualTo(customer.id());
        assertThat(session(rotatedToken)).hasValueSatisfying(rotated -> {
            assertThat(rotated.memberId()).isEqualTo(customer.id());
            assertThat(rotated.familyId()).isEqualTo(originalSession.familyId());
        });
        String otherToken = issuedRefreshToken(login(otherCustomer));

        persistWithdrawalMarker(customer);

        assertRejected(login(customer), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertThat(session(rotatedToken)).isPresent();
        assertRejected(reissue(rotatedToken), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertThat(session(rotatedToken)).isEmpty();
        assertThat(session(originalToken)).isEmpty();
        assertRejected(reissue(originalToken), HttpStatus.UNAUTHORIZED, "AUTH_011");

        String otherRotatedToken = issuedRefreshToken(reissue(otherToken));
        assertThat(session(otherRotatedToken)).hasValueSatisfying(rotated -> assertThat(rotated.memberId()).isEqualTo(otherCustomer.id()));
    }

    @Test
    @DisplayName("탈퇴한 고객은 새 소셜 연결을 시작하거나 남은 연결로 로그인할 수 없고 이전 연결 증명도 한 번만 소비된다")
    void withdrawalDeniesSocialLinkAndLogin() throws Exception {
        Member customer = saveCustomer();
        MvcTestResult passwordLogin = login(customer);
        assertThat(passwordLogin).hasStatusOk();
        String accessToken = responseField(passwordLogin, "accessToken");
        when(provider.authorizeUrl(any(SocialProvider.class), anyString())).thenReturn("https://provider.example.invalid/authorize");

        OAuthProof kakaoLink = proof(authorizeLink("kakao", accessToken));
        String kakaoSubject = "fixture-kakao-subject";
        stubProfile(SocialProvider.KAKAO, "link-kakao", kakaoLink, kakaoSubject);
        MvcTestResult linked = finishLink("kakao", accessToken, "link-kakao", kakaoLink);
        assertThat(linked).hasStatusOk();
        assertThat(linked).bodyJson().extractingPath("$.dataBody.providers[0]").isEqualTo("kakao");
        assertThat(identities.findMemberId(SocialProvider.KAKAO, kakaoSubject)).contains(customer.id());

        String socialRefresh = issuedRefreshToken(socialLogin("active-kakao-login", kakaoSubject));
        assertThat(session(socialRefresh)).hasValueSatisfying(session -> assertThat(session.memberId()).isEqualTo(customer.id()));
        OAuthProof pendingNaverLink = proof(authorizeLink("naver", accessToken));
        String naverSubject = "fixture-naver-subject";
        stubProfile(SocialProvider.NAVER, "link-naver", pendingNaverLink, naverSubject);

        persistWithdrawalMarker(customer);

        clearInvocations(provider);
        assertRejected(authorizeLink("naver", accessToken), HttpStatus.BAD_REQUEST, "AUTH_058");
        verifyNoInteractions(provider);

        assertRejected(finishLink("naver", accessToken, "link-naver", pendingNaverLink), HttpStatus.NOT_FOUND, "AUTH_003");
        assertThat(identities.findMemberId(SocialProvider.NAVER, naverSubject)).isEmpty();
        assertRejected(finishLink("naver", accessToken, "link-naver", pendingNaverLink), HttpStatus.BAD_REQUEST, "AUTH_052");
        verify(provider).authenticate(SocialProvider.NAVER, "link-naver", pendingNaverLink.state());

        assertThat(identities.findProviders(customer.id())).containsExactly(SocialProvider.KAKAO);
        assertThat(identities.findMemberId(SocialProvider.KAKAO, kakaoSubject)).contains(customer.id());
        assertRejected(socialLogin("withdrawn-kakao-login", kakaoSubject), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertThat(identities.findMemberId(SocialProvider.KAKAO, kakaoSubject)).contains(customer.id());
    }

    /** 스위치를 켜지 않은 환경의 실행 API. 켠 상태는 {@link MemberWithdrawalFlowIntegrationTest} 가 본다. */
    @Test
    @DisplayName("탈퇴 실행이 꺼져 있으면(기본값) 503 AUTH_071 이고 DB · Redis(시도 계수 포함)가 그대로이며 order 를 부르지 않는다. 미리보기는 enabled=false 로 답한다")
    void withdrawalIsOffByDefault() throws Exception {
        Member customer = saveCustomer();
        identities.append(ids.generateId(), customer.id(), SocialProvider.KAKAO, "fixture-disabled-" + customer.id());
        MvcTestResult loggedIn = login(customer);
        String accessToken = responseField(loggedIn, "accessToken");
        String refreshToken = responseField(loggedIn, "refreshToken");
        Set<String> beforeFailedLogin = redisSnapshot().keySet();
        assertRejected(login(customer.email(), "wrong-fixture-password-1"), HttpStatus.BAD_REQUEST, "AUTH_001");
        Map<String, List<Map<String, Object>>> database = databaseSnapshot();
        Map<String, String> store = redisSnapshot();
        assertThat(store).as("틀린 로그인이 만든 시도 계수").hasSize(beforeFailedLogin.size() + 1);

        for (String body : List.of("{\"currentPassword\":\"%s\",\"refreshToken\":\"%s\"}".formatted(PASSWORD, refreshToken),
            "{\"currentPassword\":\"wrong-fixture-password-1\"}", "{}")) {
            assertRejected(mvc.post().uri(WITHDRAWAL).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_JSON)
                .content(body).exchange(), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_071");
        }

        assertThat(databaseSnapshot()).isEqualTo(database);
        assertThat(redisSnapshot()).isEqualTo(store);
        verifyNoInteractions(orders);

        when(orders.observe(customer.id())).thenReturn(new MemberOrderObservationQueryResult(Instant.now(),
            Arrays.stream(ObservedOrderStatus.values()).map(status -> new OrderStatusCount(status.name(), 0)).toList(), List.of()));
        MvcTestResult preview = mvc.get().uri(WITHDRAWAL).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).exchange();
        assertThat(preview).hasStatusOk();
        assertThat(preview).bodyJson().extractingPath("$.dataBody.enabled").isEqualTo(false);
        assertThat(preview).bodyJson().extractingPath("$.dataBody.withdrawable").isEqualTo(true);
    }

    private Map<String, List<Map<String, Object>>> databaseSnapshot() {
        return Stream.of("member", "social_identity", "shipping_address", "member_agreement", "outbox")
            .collect(Collectors.toMap(Function.identity(), table -> jdbc.queryForList("select * from auth." + table + " order by id")));
    }

    /** 모든 키의 값(DUMP). 남은 TTL 은 시간이 줄이므로 넣지 않는다. */
    private Map<String, String> redisSnapshot() {
        return redis.keys("*").stream().collect(Collectors.toMap(Function.identity(), key -> HexFormat.of().formatHex(redis.dump(key))));
    }

    private Member saveCustomer() {
        return members.save(Member.signUp(ids.generateId(), "withdrawal-" + UUID.randomUUID() + "@example.invalid",
            passwordEncoder.encode(PASSWORD), "테스트 회원", null));
    }

    private void persistWithdrawalMarker(Member member) {
        Instant withdrawnAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        // 탈퇴 정책 대신 기존 계정의 자격과 소셜 식별자가 남은 상태에서 인증 경계를 검증한다.
        members.save(Member.restore(member.id(), member.email(), member.passwordHash(), member.name(), member.phone(),
            member.role(), member.version(), member.deactivatedAt(), withdrawnAt));
        assertThat(members.findById(member.id())).hasValueSatisfying(stored -> {
            assertThat(stored.withdrawnAt()).isEqualTo(withdrawnAt);
            assertThat(stored.deactivatedAt()).isNull();
        });
    }

    private MvcTestResult login(Member member) {
        return login(member.email(), PASSWORD);
    }

    private MvcTestResult login(String email, String password) {
        return mvc.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)).exchange();
    }

    private MvcTestResult reissue(String refreshToken) {
        return mvc.post().uri("/api/v1/auth/token/reissue").contentType(MediaType.APPLICATION_JSON)
            .content("{\"refreshToken\":\"%s\"}".formatted(refreshToken)).exchange();
    }

    private Optional<RefreshTokenSession> session(String refreshToken) {
        return refreshTokens.findSession(opaqueTokens.fingerprint(refreshToken));
    }

    private MvcTestResult authorizeLink(String providerName, String accessToken) {
        return mvc.post().uri(SOCIAL_ACCOUNTS + "/{provider}/authorize-url", providerName)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_JSON)
            .content("{\"currentPassword\":\"%s\"}".formatted(PASSWORD)).exchange();
    }

    private MvcTestResult finishLink(String providerName, String accessToken, String code, OAuthProof proof) {
        return mvc.post().uri(SOCIAL_ACCOUNTS + "/{provider}", providerName)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_JSON)
            .content(proof.callbackBody(code)).exchange();
    }

    private MvcTestResult socialLogin(String code, String subject) throws Exception {
        OAuthProof proof = proof(mvc.get().uri(KAKAO_LOGIN + "/authorize-url").exchange());
        stubProfile(SocialProvider.KAKAO, code, proof, subject);
        return mvc.post().uri(KAKAO_LOGIN + "/login").contentType(MediaType.APPLICATION_JSON).content(proof.callbackBody(code)).exchange();
    }

    private void stubProfile(SocialProvider socialProvider, String code, OAuthProof proof, String subject) {
        when(provider.authenticate(socialProvider, code, proof.state())).thenReturn(new SocialProfile(socialProvider, subject, null, false, null));
    }

    private static OAuthProof proof(MvcTestResult result) throws Exception {
        assertThat(result).hasStatusOk();
        return new OAuthProof(responseField(result, "state"), responseField(result, "verifier"));
    }

    private static String issuedRefreshToken(MvcTestResult result) throws Exception {
        assertThat(result).hasStatusOk();
        assertThat(responseField(result, "accessToken")).isNotBlank();
        return responseField(result, "refreshToken");
    }

    private static String responseField(MvcTestResult result, String field) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.dataBody." + field);
    }

    private static void assertRejected(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private record OAuthProof(String state, String verifier) {
        String callbackBody(String code) {
            return "{\"code\":\"%s\",\"state\":\"%s\",\"verifier\":\"%s\"}".formatted(code, state, verifier);
        }
    }
}
