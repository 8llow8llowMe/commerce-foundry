package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberLoginProcessor;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.AdjustableClock;
import com.commercefoundry.support.CustomerPasswordResetMailbox;
import com.commercefoundry.support.InMemoryAuthStoresConfig;
import com.commercefoundry.support.InMemoryCustomerPasswordResetStore;
import com.commercefoundry.support.InMemoryLoginAttemptStore;
import com.commercefoundry.support.InMemoryRefreshTokenStore;
import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 고객 비밀번호 재설정 흐름 (#1879) — 요청 → 전용 실행기 → 메일 링크 → 새 비밀번호 → 옛 비밀번호 · 옛 refresh 거절. 실제 실행기를 쓰고 Redis · SMTP 만 스텁이다.
 * 다른 흐름 테스트와 구성이 같아 컨텍스트를 같이 쓴다. 기능은 {@code application-test.yml} 이 켠다. 운영자 링크와의 교차 사용은
 * {@code AdminPasswordResetFlowIntegrationTest}(두 기능이 모두 켜진 구성)가 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryAuthStoresConfig.class)
class CustomerPasswordResetFlowIntegrationTest {

    private static final String REQUEST = "/api/v1/auth/password-reset-requests";
    private static final String RESET = "/api/v1/auth/password-reset";
    private static final String OLD = "customer-old-password-1";
    private static final String NEXT = "customer-new-password-2";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private MemberRepositoryPort members;

    @Autowired
    private SocialIdentityRepositoryPort socialIdentities;

    @Autowired
    private SnowflakeIdGenerator ids;

    @Autowired
    private PasswordEncoder passwords;

    @Autowired
    private OpaqueTokenGenerator tokens;

    @Autowired
    private MemberLoginProcessor logins;

    @Autowired
    private AuthTokenProcessor authTokens;

    @Autowired
    private CustomerPasswordResetStorePort storePort;

    @Autowired
    private InMemoryCustomerPasswordResetStore store;

    @Autowired
    private CustomerPasswordResetMailbox mailbox;

    @Autowired
    private InMemoryRefreshTokenStore refreshTokens;

    @Autowired
    private InMemoryLoginAttemptStore loginAttempts;

    @Autowired
    private AdjustableClock clock;

    @Autowired
    @Qualifier("customerPasswordResetExecutor")
    private ThreadPoolTaskExecutor executor;

    @AfterEach
    void restore() {
        awaitDelivery();
        store.clear();
        mailbox.clear();
        refreshTokens.unavailable = false;
        loginAttempts.clear();
        clock.reset();
    }

    @Test
    @DisplayName("메일 링크로 새 비밀번호를 정하면 새 비밀번호로 로그인되고, 옛 비밀번호 · 모든 기기의 옛 refresh 는 거절된다")
    void resetReplacesPasswordAndEndsSessions() {
        Member customer = customer();
        String phone = refreshOf(login(customer.email(), OLD));
        String desktop = refreshOf(login(customer.email(), OLD));
        String rotated = refreshOf(reissue(desktop));
        Member other = customer();
        String othersRefresh = refreshOf(login(other.email(), OLD));

        assertThat(request(customer.email().toUpperCase())).hasStatusOk();
        awaitDelivery();
        assertThat(mailbox.mails()).singleElement().satisfies(mail -> {
            assertThat(mail.recipient()).isEqualTo(customer.email());
            assertThat(mail.link()).matches("https://shop\\.example\\.com/password-reset#token=[A-Za-z0-9_-]{43}");
        });
        clock.advance(Duration.ofSeconds(1));
        MvcTestResult reset = reset(mailbox.latest().token(), NEXT);
        assertThat(reset).hasStatusOk();
        assertThat(reset.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(reset).bodyJson().extractingPath("$.dataBody").isNull();
        clock.advance(Duration.ofSeconds(1));

        assertCode(login(customer.email(), OLD), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertCode(reissue(phone), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertCode(reissue(rotated), HttpStatus.UNAUTHORIZED, "AUTH_011");
        String fresh = refreshOf(login(customer.email(), NEXT));
        assertThat(reissue(fresh)).as("재설정 뒤의 로그인은 이어진다").hasStatusOk();
        assertThat(reissue(othersRefresh)).as("다른 회원의 로그인은 그대로다").hasStatusOk();
    }

    @Test
    @DisplayName("가입 · 미가입 · 운영자 · 탈퇴 · 메일 실패 · 권한 저장 실패 모두 같은 200 빈 봉투이고, 활성 고객에게만 메일이 간다")
    void requestAnswerDoesNotRevealAccount() {
        Member customer = customer();
        Member admin = members.save(Member.admin(ids.generateId(), uniqueEmail(), passwords.encode(OLD), "운영자"));
        Member deactivated = members.save(admin(true));
        Member withdrawn = members.save(Member.restore(ids.generateId(), uniqueEmail(), passwords.encode(OLD), "탈퇴", null,
            MemberRole.CUSTOMER, null, null, Instant.now()));
        List<MvcTestResult> results = new ArrayList<>();
        for (String email : List.of(customer.email(), uniqueEmail(), admin.email(), deactivated.email(), withdrawn.email())) {
            results.add(request(email));
        }
        awaitDelivery();
        assertThat(mailbox.mails()).extracting(CustomerPasswordResetMailbox.Mail::recipient).containsExactly(customer.email());

        mailbox.unavailable = true;
        results.add(request(customer.email()));
        awaitDelivery();

        assertThat(mailbox.attempts()).isEqualTo(2);
        assertThat(store.grantCount()).as("발송에 실패한 링크는 폐기한다").isEqualTo(1);
        String expected = body(results.getFirst());
        assertThat(results).allSatisfy(result -> {
            assertThat(result).hasStatusOk();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(body(result)).isEqualTo(expected);
        });
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("재사용 · 만료 · 위조 · 모양 오류 · 회원 정보가 바뀐 링크는 같은 400 AUTH_066 이고, 이메일 · 토큰 · 비밀번호가 응답 · 로그에 없다")
    void invalidLinksShareOneAnswer(CapturedOutput output) {
        Member customer = customer();
        String used = requestedToken(customer);
        assertThat(reset(used, NEXT)).hasStatusOk();
        String expired = requestedToken(customer);
        clock.advance(Duration.ofMinutes(30));
        MvcTestResult expiry = reset(expired, OLD);
        clock.reset();
        store.clear();
        String stale = requestedToken(customer);
        String winner = requestedToken(customer);
        assertThat(reset(winner, NEXT)).hasStatusOk();

        List<MvcTestResult> rejected = List.of(expiry, reset(used, OLD), reset(stale, OLD), reset("a".repeat(43), OLD), reset("malformed", OLD));

        String expected = body(rejected.getFirst());
        assertThat(rejected).allSatisfy(result -> {
            assertCode(result, HttpStatus.BAD_REQUEST, "AUTH_066");
            assertThat(body(result)).isEqualTo(expected);
        });
        assertThat(login(customer.email(), NEXT)).hasStatusOk();
        assertThat(output.getAll()).doesNotContain(customer.email(), used, expired, stale, winner, NEXT, OLD);
    }

    @Test
    @DisplayName("운영자 · 탈퇴 회원을 가리키는 권한이 있어도 사용 시점에 역할을 다시 검사해 AUTH_066 이고 비밀번호는 그대로다")
    void roleIsCheckedAtUse() {
        Member admin = members.save(Member.admin(ids.generateId(), uniqueEmail(), passwords.encode(OLD), "운영자"));
        String token = tokens.generate();
        storePort.save(tokens.fingerprint(token), new CustomerPasswordResetGrant(admin.id(), admin.version()), Duration.ofMinutes(30));

        assertCode(reset(token, NEXT), HttpStatus.BAD_REQUEST, "AUTH_066");

        assertThat(members.findById(admin.id()).orElseThrow().passwordHash()).isEqualTo(admin.passwordHash());
    }

    @Test
    @DisplayName("쓸 수 없는 난수 비밀번호로 만든 소셜 · 이관 고객도 재설정 뒤 이메일로 로그인되고 소셜 연결은 남는다")
    void socialCustomerCanUsePasswordAfterReset() {
        Member customer = members.save(Member.signUp(ids.generateId(), uniqueEmail(), passwords.encode(UUID.randomUUID().toString()), "소셜 회원", null));
        String subject = "reset-fixture-" + customer.id();
        socialIdentities.append(ids.generateId(), customer.id(), SocialProvider.KAKAO, subject);

        assertThat(reset(requestedToken(customer), NEXT)).hasStatusOk();

        clock.advance(Duration.ofSeconds(1));
        assertThat(login(customer.email(), NEXT)).hasStatusOk();
        assertThat(socialIdentities.findMemberId(SocialProvider.KAKAO, subject)).contains(customer.id());
    }

    @Test
    @DisplayName("세션 폐기에 실패하면 503 AUTH_013 이고 비밀번호가 롤백된다 — 옛 세션이 남은 성공은 없다")
    void revocationFailureRollsBackPassword() {
        Member customer = customer();
        String refresh = refreshOf(login(customer.email(), OLD));
        String token = requestedToken(customer);
        refreshTokens.unavailable = true;

        assertCode(reset(token, NEXT), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_013");
        refreshTokens.unavailable = false;

        assertThat(login(customer.email(), OLD)).hasStatusOk();
        assertThat(reissue(refresh)).hasStatusOk();
        assertCode(reset(token, NEXT), HttpStatus.BAD_REQUEST, "AUTH_066");
    }

    @Test
    @DisplayName("같은 이메일의 넷째 요청은 가입 여부와 무관하게 429 AUTH_067 + Retry-After 이고 다른 이메일은 막지 않는다")
    void emailLimit() {
        Member customer = customer();
        for (String email : List.of(customer.email(), uniqueEmail())) {
            for (int i = 0; i < 3; i++) {
                assertThat(request(email)).hasStatusOk();
            }
            MvcTestResult limited = request(email.toUpperCase());
            assertCode(limited, HttpStatus.TOO_MANY_REQUESTS, "AUTH_067");
            assertThat(Long.parseLong(limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER))).isBetween(1L, 900L);
        }
        awaitDelivery();
        assertThat(mailbox.mails()).hasSize(3);
        assertThat(request(uniqueEmail())).hasStatusOk();
        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        assertThat(request(customer.email())).hasStatusOk();
    }

    @Test
    @DisplayName("시도 계수 저장소 장애면 가입 여부와 무관하게 같은 503 AUTH_013 이고 메일이 없다")
    void limiterOutage() {
        Member customer = customer();
        store.unavailable = true;

        MvcTestResult existing = request(customer.email());
        MvcTestResult absent = request(uniqueEmail());
        awaitDelivery();

        assertCode(existing, HttpStatus.SERVICE_UNAVAILABLE, "AUTH_013");
        assertThat(absent).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(body(absent)).isEqualTo(body(existing));
        assertThat(mailbox.attempts()).isZero();
    }

    @Test
    @DisplayName("비밀번호를 여러 번 틀려 로그인이 막힌 고객도 재설정하면 바로 로그인된다")
    void resetClearsLoginAttempts() {
        Member customer = customer();
        for (int i = 0; i < 5; i++) {
            assertCode(login(customer.email(), "wrong-password-1"), HttpStatus.BAD_REQUEST, "AUTH_001");
        }
        assertCode(login(customer.email(), OLD), HttpStatus.TOO_MANY_REQUESTS, "AUTH_040");

        assertThat(reset(requestedToken(customer), NEXT)).hasStatusOk();

        assertThat(login(customer.email(), NEXT)).hasStatusOk();
    }

    @Test
    @DisplayName("로그인과 겹쳐도 옛 비밀번호 세션이 남지 않는다 — 비교 뒤 재설정되면 재확인이 거절하고, 재확인 뒤 재설정되면 refresh 회전이 거절된다")
    void concurrentLoginDoesNotSurviveReset() {
        Member customer = customer();
        Instant loginStartedAt = clock.instant();
        Member authenticated = logins.authenticate(Optional.of(customer), OLD);
        Member revalidated = logins.revalidateCustomer(authenticated);
        clock.advance(Duration.ofSeconds(1));
        assertThat(reset(requestedToken(customer), NEXT)).hasStatusOk();
        clock.advance(Duration.ofSeconds(1));

        assertThatThrownBy(() -> logins.revalidateCustomer(authenticated)).isInstanceOfSatisfying(MemberException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.LOGIN_FAILED));
        String late = authTokens.issueForLogin(revalidated, loginStartedAt).refreshToken();
        assertCode(reissue(late), HttpStatus.UNAUTHORIZED, "AUTH_011");
    }

    private Member customer() {
        return members.save(Member.signUp(ids.generateId(), uniqueEmail(), passwords.encode(OLD), "홍길동", null));
    }

    private Member admin(boolean deactivated) {
        return Member.restore(ids.generateId(), uniqueEmail(), passwords.encode(OLD), "운영자", null, MemberRole.ADMIN, null, deactivated ? Instant.now() : null);
    }

    private String requestedToken(Member customer) {
        assertThat(request(customer.email())).hasStatusOk();
        awaitDelivery();
        return mailbox.latest().token();
    }

    /** 전용 실행기가 넣은 일을 모두 끝낼 때까지 기다린다. */
    private void awaitDelivery() {
        ThreadPoolExecutor pool = executor.getThreadPoolExecutor();
        Instant deadline = Instant.now().plusSeconds(10);
        while (pool.getCompletedTaskCount() < pool.getTaskCount() || !pool.getQueue().isEmpty()) {
            assertThat(Instant.now()).as("전용 실행기가 10초 안에 끝나지 않았다").isBefore(deadline);
            Thread.onSpinWait();
        }
    }

    private MvcTestResult request(String email) {
        return mvc.post().uri(REQUEST).contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"%s\"}".formatted(email)).exchange();
    }

    private MvcTestResult reset(String token, String password) {
        return mvc.post().uri(RESET).contentType(MediaType.APPLICATION_JSON)
            .content("{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, password)).exchange();
    }

    private MvcTestResult login(String email, String password) {
        return mvc.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)).exchange();
    }

    private MvcTestResult reissue(String refreshToken) {
        return mvc.post().uri("/api/v1/auth/token/reissue").contentType(MediaType.APPLICATION_JSON)
            .content("{\"refreshToken\":\"%s\"}".formatted(refreshToken)).exchange();
    }

    private static String refreshOf(MvcTestResult result) {
        assertThat(result).hasStatusOk();
        return JsonPath.read(body(result), "$.dataBody.refreshToken");
    }

    private static void assertCode(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private static String uniqueEmail() {
        return "reset-" + UUID.randomUUID() + "@example.com";
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
