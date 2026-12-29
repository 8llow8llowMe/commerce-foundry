package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.member.adapter.out.client.mail.SignupEmailCodeSmtpAdapter;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort.Outcome;
import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.InMemoryAuthStoresConfig;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {
    "auth.signup-email-verification.enabled=true",
    "auth.customer-password-reset.smtp-host=127.0.0.1",
    "spring.datasource.url=jdbc:h2:mem:signup-email-verification;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS auth"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryAuthStoresConfig.class)
@Testcontainers
@EnabledWithDockerOrOnCi
class SignupEmailVerificationFlowIntegrationTest {

    private static final String SIGNUP = "/api/v1/auth/sign-up";
    private static final String SEND = SIGNUP + "/email-verification-requests";
    private static final String VERIFY = SIGNUP + "/email-verifications";
    private static final String SUBJECT = "A".repeat(22);
    private static final String OTHER_SUBJECT = "B".repeat(22);
    private static final String REDIS_PASSWORD = "signup-redis-test-only";
    private static final String KEY_PREFIX = "auth:signup-email-verification-";

    private static final Pattern MAIL_CODE = Pattern.compile("Sign-up verification code: ([0-9]{6})");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379)
        .withCommand("redis-server", "--requirepass", REDIS_PASSWORD);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
    }

    @Autowired private MockMvcTester mvc;
    @Autowired private StringRedisTemplate redis;
    @Autowired private MemberRepositoryPort members;
    @Autowired private SignupEmailVerificationStorePort store;
    @Autowired private SignupEmailCodeSmtpAdapter mail;
    @Autowired @Qualifier("signupEmailVerificationExecutor") private ThreadPoolTaskExecutor executor;

    private final LinkedBlockingQueue<SimpleMailMessage> mailbox = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<SimpleMailMessage> failedDeliveryAttempts = new LinkedBlockingQueue<>();
    private JavaMailSender originalSender;
    private final AtomicBoolean mailUnavailable = new AtomicBoolean();

    @BeforeEach
    void captureMail() {
        redis.delete(redis.keys(KEY_PREFIX + "*"));
        JavaMailSender smtp = mock(JavaMailSender.class);
        doAnswer(invocation -> {
            var message = new SimpleMailMessage(invocation.getArgument(0, SimpleMailMessage.class));
            if (mailUnavailable.get()) {
                failedDeliveryAttempts.add(message);
                throw new MailSendException("synthetic SMTP failure");
            }
            mailbox.add(message);
            return null;
        }).when(smtp).send(any(SimpleMailMessage.class));
        originalSender = (JavaMailSender) ReflectionTestUtils.getField(mail, "sender");
        ReflectionTestUtils.setField(mail, "sender", smtp);
    }

    @AfterEach
    void drainMail() {
        try {
            await().atMost(Duration.ofSeconds(10)).until(() -> executor.getActiveCount() == 0 && executor.getThreadPoolExecutor().getQueue().isEmpty());
        } finally {
            if (originalSender != null) {
                ReflectionTestUtils.setField(mail, "sender", originalSender);
            }
        }
    }

    @Test
    @DisplayName("정규화한 주소의 증표로 동시에 가입하면 하나만 생성되고 기존 로그인으로 로그인한다")
    void signupConsumesProofOnce() throws Exception {
        String email = email();
        assertError(signUp(email, null), HttpStatus.BAD_REQUEST, "AUTH_080");
        assertError(post(SEND, emailJson(email), null), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_081");
        assertThat(members.findByEmail(email)).isEmpty();

        MvcTestResult sent = send(email.toUpperCase(Locale.ROOT), SUBJECT);
        assertThat(sent).hasStatus(HttpStatus.ACCEPTED);
        assertThat(sent).bodyJson().extractingPath("$.dataBody").isNull();
        String code = activeCode(email);
        assertError(verify(email(), code), HttpStatus.BAD_REQUEST, "AUTH_079");

        MvcTestResult verified = verify(email, code);
        assertThat(verified).hasStatus(HttpStatus.OK).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(verified).bodyJson().extractingPath("$.dataBody.expiresIn").isEqualTo(300);
        String proof = proof(verified);
        assertError(verify(email, code), HttpStatus.BAD_REQUEST, "AUTH_079");
        assertError(signUp(email(), proof), HttpStatus.BAD_REQUEST, "AUTH_080");

        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> { start.await(); return signUp(email, proof); });
            var second = workers.submit(() -> { start.await(); return signUp(email, proof); });
            start.countDown();
            MvcTestResult a = first.get(10, TimeUnit.SECONDS);
            MvcTestResult b = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[] {a.getResponse().getStatus(), b.getResponse().getStatus()}).containsExactlyInAnyOrder(201, 400);
            assertError(a.getResponse().getStatus() == 400 ? a : b, HttpStatus.BAD_REQUEST, "AUTH_080");
        }
        assertThat(members.findByEmail(email)).isPresent();
        assertError(signUp(email, proof), HttpStatus.BAD_REQUEST, "AUTH_080");
        assertThat(post("/api/v1/auth/login", """
            {"email":"%s","password":"samplePass1!"}
            """.formatted(email), SUBJECT)).hasStatus(HttpStatus.OK);

        redis.expire(onlyKey("cooldown"), Duration.ZERO);
        MvcTestResult existing = send(email, SUBJECT);
        MvcTestResult unknown = send(email(), SUBJECT);
        assertThat(existing).hasStatus(HttpStatus.ACCEPTED);
        assertThat(unknown).hasStatus(HttpStatus.ACCEPTED);
        assertThat(existing.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .isEqualTo(unknown.getResponse().getContentAsString(StandardCharsets.UTF_8));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(redis.keys(KEY_PREFIX + "code:*")).hasSize(2));
    }

    @Test
    @DisplayName("재발송 대기·오입력 상한·코드 교체·증표 만료를 Redis에서 적용한다")
    void retriesReplacementAndProofExpiry() throws Exception {
        String email = email();
        assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        String original = activeCode(email);
        retryAfter(assertError(send(email, SUBJECT), HttpStatus.TOO_MANY_REQUESTS, "AUTH_041"), 60);
        String incorrect = "000000".equals(original) ? "111111" : "000000";
        for (int i = 0; i < SignupEmailPolicy.CODE_ATTEMPTS; i++) {
            assertError(verify(email, incorrect), HttpStatus.BAD_REQUEST, "AUTH_079");
        }
        retryAfter(assertError(verify(email, original), HttpStatus.TOO_MANY_REQUESTS, "AUTH_041"), 600);
        redis.expire(onlyKey("cooldown"), Duration.ZERO);
        assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        String replacement = activeCode(email);
        assertThat(replacement).isNotEqualTo(original);
        assertError(verify(email, original), HttpStatus.BAD_REQUEST, "AUTH_079");
        String proof = proof(verify(email, replacement));
        String proofKey = onlyKey("proof");
        assertThat(redis.getExpire(proofKey)).isBetween(295L, 300L);
        redis.expire(proofKey, Duration.ZERO);
        assertError(signUp(email, proof), HttpStatus.BAD_REQUEST, "AUTH_080");
        assertThat(members.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("메일 장애 시 전달되지 않은 코드가 대기에 머물고 만료된 코드도 인증할 수 없다")
    void failedDeliveryAndExpiredCodeCannotVerify() throws Exception {
        String email = email();
        mailUnavailable.set(true);
        assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        String code = codeFrom(failedDeliveryAttempts, email);
        assertThat(mailbox).isEmpty();
        assertError(verify(email, code), HttpStatus.BAD_REQUEST, "AUTH_079");
        assertThat(redis.opsForHash().get(onlyKey("code"), "state")).isEqualTo("pending");
        assertError(signUp(email, null), HttpStatus.BAD_REQUEST, "AUTH_080");

        redis.expire(onlyKey("cooldown"), Duration.ZERO);
        mailUnavailable.set(false);
        assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        String replacement = activeCode(email);
        String codeKey = onlyKey("code");
        assertThat(redis.getExpire(codeKey)).isBetween(595L, 600L);
        redis.expire(codeKey, Duration.ZERO);
        assertError(verify(email, replacement), HttpStatus.BAD_REQUEST, "AUTH_079");
        assertThat(members.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("늦은 SMTP 성공은 재발송으로 교체된 코드에 영향을 주지 않는다")
    void lateDeliveryCannotActivateReplacement() {
        String email = email();
        assertThat(store.reserve(email, "first-issuance", "123456").outcome()).isEqualTo(Outcome.ALLOWED);
        redis.expire(onlyKey("cooldown"), Duration.ZERO);
        assertThat(store.reserve(email, "second-issuance", "654321").outcome()).isEqualTo(Outcome.ALLOWED);
        redis.expire(onlyKey("cooldown"), Duration.ZERO);
        assertThat(store.reserve(email, "third-issuance", "123456").outcome()).isEqualTo(Outcome.CODE_COLLISION);
        store.activate(email, "first-issuance");
        assertThat(store.verify(email, "654321", "synthetic-proof").outcome()).isEqualTo(Outcome.INVALID);
        store.activate(email, "second-issuance");
        assertThat(store.verify(email, "123456", "synthetic-proof").outcome()).isEqualTo(Outcome.INVALID);
        assertThat(store.verify(email, "654321", "synthetic-proof").outcome()).isEqualTo(Outcome.ALLOWED);
    }

    @Test
    @DisplayName("증표 저장소 오류는 503으로 닫히고 가입 레코드를 만들지 않는다")
    void storageFailureIsClosed() throws Exception {
        String email = email();
        assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        String proof = proof(verify(email, activeCode(email)));
        String key = onlyKey("proof");
        redis.delete(key);
        redis.opsForHash().put(key, "synthetic", "wrong-type");
        redis.expire(key, Duration.ofMinutes(1));
        assertError(signUp(email, proof), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_013");
        assertThat(members.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("발송 요청은 주소와 주체의 한도를 독립적으로 적용한다")
    void admissionLimitsAddressAndSubject() {
        String email = email();
        for (int i = 0; i < SignupEmailPolicy.Operation.SEND.emailLimit; i++) {
            assertThat(send(email, SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
            redis.expire(onlyKey("cooldown"), Duration.ZERO);
        }
        retryAfter(assertError(send(email, OTHER_SUBJECT), HttpStatus.TOO_MANY_REQUESTS, "AUTH_041"), 600);
        for (int i = SignupEmailPolicy.Operation.SEND.emailLimit; i < SignupEmailPolicy.Operation.SEND.subjectLimit; i++) {
            assertThat(send(email(), SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
        }
        retryAfter(assertError(send(email(), SUBJECT), HttpStatus.TOO_MANY_REQUESTS, "AUTH_041"), 600);
        assertThat(send(email(), OTHER_SUBJECT)).hasStatus(HttpStatus.ACCEPTED);
    }

    private static void retryAfter(MvcTestResult response, int maximum) {
        assertThat(Integer.parseInt(response.getResponse().getHeader(HttpHeaders.RETRY_AFTER))).isBetween(1, maximum);
    }

    private String activeCode(String email) throws InterruptedException {
        String code = codeFrom(mailbox, email);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(redis.opsForHash().get(onlyKey("code"), "state")).isEqualTo("active"));
        return code;
    }

    private static String codeFrom(LinkedBlockingQueue<SimpleMailMessage> messages, String email) throws InterruptedException {
        SimpleMailMessage message = messages.poll(5, TimeUnit.SECONDS);
        assertThat(message).isNotNull();
        assertThat(message.getTo()).containsExactly(email);
        assertThat(message.getText()).isNotNull();
        var code = MAIL_CODE.matcher(message.getText());
        assertThat(code.find()).isTrue();
        return code.group(1);
    }

    private String onlyKey(String dimension) {
        var keys = redis.keys(KEY_PREFIX + dimension + ":*");
        assertThat(keys).hasSize(1);
        return keys.iterator().next();
    }

    private MvcTestResult send(String email, String subject) {
        return post(SEND, emailJson(email), subject);
    }

    private MvcTestResult verify(String email, String code) {
        return post(VERIFY, """
            {"email":"%s","code":"%s"}
            """.formatted(email, code), SUBJECT);
    }

    private MvcTestResult signUp(String email, String proof) {
        String proofField = proof == null ? "" : ",\"emailVerificationToken\":\"" + proof + "\"";
        return post(SIGNUP, """
            {"email":"%s","password":"samplePass1!","name":"홍길동"%s,
             "agreements":{"termsOfService":true,"privacyPolicy":true,"marketing":false}}
            """.formatted(email, proofField), SUBJECT);
    }

    private MvcTestResult post(String path, String body, String subject) {
        var request = mvc.post().uri(path).contentType(MediaType.APPLICATION_JSON).content(body);
        if (subject != null) {
            request.header("X-Client-Subject", subject);
        }
        return request.exchange();
    }

    private static MvcTestResult assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        return result;
    }

    private static String proof(MvcTestResult result) throws Exception {
        assertThat(result).hasStatus(HttpStatus.OK);
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.dataBody.emailVerificationToken");
    }

    private static String emailJson(String email) {
        return "{\"email\":\"" + email + "\"}";
    }

    private static String email() {
        return UUID.randomUUID() + "@example.com";
    }
}
