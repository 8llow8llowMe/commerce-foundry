package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 탈퇴가 같은 회원의 다른 요청과 겹칠 때 (#884, {@code security-guide.md} §13). 두 요청 모두 HTTP 로 실제 Facade 를 지난다.
 * 순서는 시간이 아니라 관문({@link Gate})과 {@code pg_locks} 로 정한다 — 한쪽을 커밋 전에 세워 두고, 다른 쪽이 행 잠금을 기다리는 것을 본 뒤 보낸다.
 */
@EnabledWithDockerOrOnCi
class MemberWithdrawalConcurrencyIntegrationTest extends MemberWithdrawalIntegrationSupport {

    private static final String SOCIAL_ACCOUNTS = "/api/v1/members/me/social-accounts";
    private static final String NEW_PASSWORD = "withdrawal-changed-2";

    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private CustomerPasswordResetStorePort passwordResets;
    @Autowired
    private OpaqueTokenGenerator opaqueTokens;

    private ExecutorService executor;
    private Member customer;
    private Session session;

    @BeforeEach
    void setUp() {
        executor = Executors.newFixedThreadPool(2);
        renew();
    }

    @AfterEach
    void shutDown() throws InterruptedException {
        executor.shutdownNow();
        // 행 잠금을 기다리는 스레드는 인터럽트로 멈추지 않는다. 남겨 두면 다음 시험이 그 대기를 자기 것으로 센다
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("동시 탈퇴 — 하나만 성공하고, 기다린 쪽은 AUTH_003 이며 이벤트는 한 건이다")
    void withdrawals() {
        assertRejected(withdrawalFirst(() -> withdrawWithPassword(session)), HttpStatus.NOT_FOUND, "AUTH_003");
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("배송지 추가 — 탈퇴가 먼저면 AUTH_003, 추가가 먼저면 탈퇴가 그 배송지까지 지운다")
    void addressCreation() {
        assertRejected(withdrawalFirst(() -> addAddress(session)), HttpStatus.NOT_FOUND, "AUTH_003");
        assertWithdrawn(customer.id());

        renew();
        assertThat(withdrawalSecond(() -> addAddress(session))).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("배송지 수정 — 탈퇴가 먼저면 AUTH_022 이고 지운 배송지를 되살리지 않는다. 수정이 먼저면 탈퇴가 기다렸다 지운다")
    void addressUpdate() {
        assertRejected(withdrawalFirst(this::updateAddress), HttpStatus.CONFLICT, "AUTH_022");
        assertWithdrawn(customer.id());

        renew();
        assertThat(withdrawalSecond(this::updateAddress)).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("프로필 수정 — 탈퇴 커밋 전에 읽은 옛 이름 · 전화는 저장되지 않는다(AUTH_004). 수정이 먼저면 탈퇴가 새 값을 익명화한다")
    void profileUpdate() {
        assertRejected(withdrawalFirst(this::updateProfile), HttpStatus.CONFLICT, "AUTH_004");
        assertWithdrawn(customer.id());

        renew();
        assertThat(withdrawalSecond(this::updateProfile)).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("프로필 수정 — 옛 값을 읽어 둔 채 탈퇴가 완전히 끝난 뒤 저장해도 AUTH_004 이고 익명화가 되돌려지지 않는다")
    void staleProfileSavedAfterWithdrawal() {
        Gate beforeSave = new Gate();
        long id = customer.id();
        doAnswer(call -> {
            beforeSave.pass();
            return call.callRealMethod();
        }).when(members).save(argThat(member -> member != null && member.id() == id && "새 이름".equals(member.name())));

        Future<MvcTestResult> stale = executor.submit(this::updateProfile);
        beforeSave.awaitReached();
        assertThat(withdrawWithPassword(session)).hasStatusOk();
        Map<String, Object> anonymized = memberRow(id);
        beforeSave.open();

        assertRejected(join(stale), HttpStatus.CONFLICT, "AUTH_004");
        assertThat(memberRow(id)).isEqualTo(anonymized);
        assertWithdrawn(id);
    }

    @Test
    @DisplayName("수신 동의 변경 — 탈퇴가 먼저면 AUTH_004 이고 이력이 늘지 않는다. 변경이 먼저면 이력을 남기고 탈퇴한다")
    void consentUpdate() {
        assertRejected(withdrawalFirst(this::revokeConsent), HttpStatus.CONFLICT, "AUTH_004");
        assertWithdrawn(customer.id());
        assertThat(rows("member_agreement", customer.id())).isEqualTo(1);
        assertThat(events(customer.id())).containsExactly("member-withdrawn");

        renew();
        assertThat(withdrawalSecond(this::revokeConsent)).hasStatusOk();
        assertWithdrawn(customer.id());
        assertThat(rows("member_agreement", customer.id())).isEqualTo(2);
    }

    /** 로그인은 비밀번호를 비교한 뒤 회원 행을 잠가 다시 본다. 그 확인을 지나 토큰을 저장하기 직전에 탈퇴가 끝나는 틈은 폐기 시각이 막는다. */
    @Test
    @DisplayName("비밀번호 로그인 — 탈퇴가 먼저면 AUTH_001 이다. 확인을 지난 로그인이 탈퇴 뒤에 토큰을 받아도 재발급은 AUTH_011 이다")
    void passwordLogin() {
        assertRejected(withdrawalFirst(() -> attemptLogin(customer.email())), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertWithdrawn(customer.id());

        renew();
        Gate beforeSave = new Gate();
        doAnswer(call -> {
            beforeSave.pass();
            return call.callRealMethod();
        }).when(refreshTokens).saveNewFamily(anyString(), eq(customer.id()), anyString(), any(), any());
        Future<MvcTestResult> login = executor.submit(() -> attemptLogin(customer.email()));
        beforeSave.awaitReached();
        assertThat(withdrawWithPassword(session)).hasStatusOk();
        beforeSave.open();

        Session issuedAfterCommit = Session.of(join(login));
        assertRejected(reissue(issuedAfterCommit.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        // access 의 발급 시각은 로그인을 시작한 때라 폐기보다 앞선다
        assertRejected(withdrawWithPassword(issuedAfterCommit), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("재발급 — 탈퇴 커밋 전에 받은 새 refresh 도 AUTH_011 이고, 회전 직전에 탈퇴가 끝나면 회전 자체가 AUTH_011 이다")
    void tokenReissue() {
        Session reissuedBeforeCommit = Session.of(whileWithdrawing(() -> reissue(session.refreshToken())));
        assertRejected(reissue(reissuedBeforeCommit.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");

        renew();
        Session otherDevice = login(customer);
        Gate beforeRotation = new Gate();
        long id = customer.id();
        doAnswer(call -> {
            beforeRotation.pass();
            return call.callRealMethod();
        }).when(refreshTokens).rotate(argThat(target -> target != null && target.memberId() == id), anyString(), any(), any());
        Future<MvcTestResult> reissue = executor.submit(() -> reissue(otherDevice.refreshToken()));
        beforeRotation.awaitReached();
        assertThat(withdrawWithPassword(session)).hasStatusOk();
        beforeRotation.open();

        assertRejected(join(reissue), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertWithdrawn(id);
    }

    @Test
    @DisplayName("소셜 로그인 — 탈퇴가 먼저면 지워지는 연결로 로그인되지 않는다(AUTH_001). 로그인이 먼저면 탈퇴 뒤 그 refresh 는 AUTH_011 이다")
    void linkedSocialLogin() {
        assertRejected(withdrawalFirst(() -> socialLogin(subject(customer.id()))), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertWithdrawn(customer.id());

        renew();
        AtomicReference<MvcTestResult> loggedIn = new AtomicReference<>();
        assertThat(withdrawalSecond(() -> {
            loggedIn.set(socialLogin(subject(customer.id())));
            return loggedIn.get();
        })).hasStatusOk();
        assertRejected(reissue(Session.of(loggedIn.get()).refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("소셜 연결 완료 — 탈퇴가 먼저면 AUTH_003 이고 연결이 남지 않는다. 연결이 먼저면 탈퇴가 그 연결까지 지운다")
    void socialLink() {
        assertRejected(withdrawalFirst(pendingNaverLink()), HttpStatus.NOT_FOUND, "AUTH_003");
        assertWithdrawn(customer.id());

        renew();
        assertThat(withdrawalSecond(pendingNaverLink())).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("소셜 연결 해제 — 탈퇴가 먼저면 AUTH_003, 해제가 먼저면 모든 로그인이 끊겨 탈퇴가 AUTH_011 이고 회원은 그대로다")
    void socialDisconnection() {
        assertRejected(withdrawalFirst(this::disconnectKakao), HttpStatus.NOT_FOUND, "AUTH_003");
        assertWithdrawn(customer.id());

        renew();
        assertThat(revokingFirst(this::disconnectKakao)).hasStatusOk();
        assertThat(memberRow(customer.id()).get("withdrawn_at")).isNull();
        assertThat(rows("shipping_address", customer.id())).isEqualTo(1);
        assertThat(rows("social_identity", customer.id())).isZero();
        assertThat(events(customer.id())).isEmpty();
    }

    @Test
    @DisplayName("비밀번호 재설정 — 탈퇴가 먼저면 링크가 AUTH_066 이고 비밀번호가 생기지 않는다. 재설정이 먼저면 탈퇴가 AUTH_011 이고 회원은 그대로다")
    void passwordReset() {
        assertRejected(withdrawalFirst(resetPassword()), HttpStatus.BAD_REQUEST, "AUTH_066");
        assertWithdrawn(customer.id());

        renew();
        assertThat(revokingFirst(resetPassword())).hasStatusOk();
        Map<String, Object> row = memberRow(customer.id());
        assertThat(row.get("withdrawn_at")).isNull();
        assertThat(row.get("email")).isEqualTo(customer.email());
        assertThat(passwordEncoder.matches(NEW_PASSWORD, (String) row.get("password_hash"))).isTrue();
        assertThat(rows("shipping_address", customer.id())).isEqualTo(1);
        assertThat(events(customer.id())).isEmpty();
    }

    @Test
    @DisplayName("다른 변경이 회원 행을 5초 넘게 쥐면 AUTH_074 이고 아무것도 바뀌지 않는다. 풀리면 같은 로그인으로 탈퇴한다")
    void lockWaitTimeout() {
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.queryForMap("select id from auth.member where id = ? for update", customer.id());
            assertRejected(join(executor.submit(() -> withdrawWithPassword(session))), HttpStatus.CONFLICT, "AUTH_074");
        });

        assertThat(everythingOf(customer.id())).isEqualTo(before);
        assertThat(refreshTokens.findMemberRevokedAt(customer.id())).isEmpty();
        assertThat(withdrawWithPassword(session)).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    /** 문장을 기다리는 동안이 아니라 문장과 문장 사이에 상한이 지나는 경우다. 상한이 지나야 해서 여기만 시간을 흘려보낸다. */
    @Test
    @DisplayName("5초 상한이 문장 사이에 지나도 AUTH_074 이고 아무것도 바뀌지 않는다. 폐기까지 가지 않는다")
    void deadlineBetweenStatements() {
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());
        doAnswer(call -> {
            Object result = call.callRealMethod();
            assertThat(new CountDownLatch(1).await(5_200, TimeUnit.MILLISECONDS)).isFalse();
            return result;
        }).when(withdrawnEvents).withdrawn(eq(customer.id()), any());

        assertRejected(withdrawWithPassword(session), HttpStatus.CONFLICT, "AUTH_074");

        assertThat(everythingOf(customer.id())).isEqualTo(before);
        assertThat(refreshTokens.findMemberRevokedAt(customer.id())).isEmpty();
        assertThat(reissue(session.refreshToken())).hasStatusOk();
    }

    /** 새 회원과 로그인. 한 시험에서 반대 순서를 이어서 볼 때도 쓴다. */
    private void renew() {
        customer = registerPasswordCustomer();
        session = login(customer);
    }

    /** 탈퇴를 커밋 전에 세워 두고 상대를 보낸다. 상대가 행 잠금을 기다리는 것을 본 뒤 탈퇴를 커밋시키고, 상대의 응답을 돌려준다. */
    private MvcTestResult withdrawalFirst(Callable<MvcTestResult> other) {
        return race(other, true);
    }

    /** {@link #withdrawalFirst} 와 같지만 행 잠금을 기다리지 않는 상대다. 탈퇴가 커밋하기 전에 끝난다. */
    private MvcTestResult whileWithdrawing(Callable<MvcTestResult> other) {
        return race(other, false);
    }

    private MvcTestResult race(Callable<MvcTestResult> other, boolean waitsForRow) {
        Gate beforeCommit = new Gate();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            beforeCommit.pass();
            return result;
        }).when(withdrawnEvents).withdrawn(eq(customer.id()), any());
        Future<MvcTestResult> withdrawal = executor.submit(() -> withdrawWithPassword(session));
        beforeCommit.awaitReached();
        Future<MvcTestResult> counterpart = executor.submit(other);
        if (waitsForRow) {
            awaitRowLockWait();
            assertThat(counterpart.isDone()).isFalse();
        } else {
            join(counterpart);
            assertThat(withdrawal.isDone()).isFalse();
        }
        beforeCommit.open();
        assertThat(join(withdrawal)).hasStatusOk();
        return join(counterpart);
    }

    /** 상대를 성공시키되 커밋은 미뤄 두고 탈퇴를 보낸다. 탈퇴가 행 잠금을 기다리는 것을 본 뒤 커밋하고, 탈퇴의 응답을 돌려준다. */
    private MvcTestResult withdrawalSecond(Callable<MvcTestResult> other) {
        AtomicReference<Future<MvcTestResult>> withdrawal = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(call(other)).hasStatus2xxSuccessful();
            withdrawal.set(executor.submit(() -> withdrawWithPassword(session)));
            awaitRowLockWait();
        });
        return join(withdrawal.get());
    }

    /**
     * 모든 로그인을 끊는 상대를 폐기 직전에 세워 두고 탈퇴를 보낸다. 탈퇴는 그때 재확인을 이미 지났으므로 잠근 뒤의 폐기 시각 확인만이 막는다.
     *
     * @return 상대의 응답. 탈퇴가 AUTH_011 인 것은 여기서 본다
     */
    private MvcTestResult revokingFirst(Callable<MvcTestResult> other) {
        Gate beforeRevocation = new Gate();
        doAnswer(call -> {
            beforeRevocation.pass();
            return call.callRealMethod();
        }).when(refreshTokens).revokeMemberFamilies(eq(customer.id()), any(), any());
        Future<MvcTestResult> counterpart = executor.submit(other);
        beforeRevocation.awaitReached();
        Future<MvcTestResult> withdrawal = executor.submit(() -> withdrawWithPassword(session));
        awaitRowLockWait();
        beforeRevocation.open();
        assertRejected(join(withdrawal), HttpStatus.UNAUTHORIZED, "AUTH_011");
        return join(counterpart);
    }

    private MvcTestResult updateAddress() {
        long addressId = jdbc.queryForObject("select id from auth.shipping_address where member_id = ?", Long.class, customer.id());
        return send(mvc.put().uri("/api/v1/members/me/shipping-addresses/{addressId}", addressId), session, """
            {"label":"회사","recipientName":"홍길동","recipientPhone":"010-1234-5678","countryCode":"KR","postalCode":"04524",\
            "addressLine1":"서울특별시 중구 세종대로 110"}""");
    }

    private MvcTestResult updateProfile() {
        return send(mvc.patch().uri("/api/v1/members/me"), session, "{\"name\":\"새 이름\",\"phone\":\"010-9999-8888\"}");
    }

    private MvcTestResult revokeConsent() {
        return send(mvc.put().uri("/api/v1/members/me/marketing-consent"), session, "{\"marketing\":false,\"night\":false}");
    }

    private MvcTestResult disconnectKakao() {
        return post(SOCIAL_ACCOUNTS + "/kakao/disconnection", session, "{\"currentPassword\":\"%s\"}".formatted(PASSWORD));
    }

    /** 제공자 화면까지 다녀온 네이버 연결. 부르면 연결을 완료한다. */
    private Callable<MvcTestResult> pendingNaverLink() {
        given(provider.authorizeUrl(any(SocialProvider.class), anyString())).willReturn("https://provider.example.invalid/authorize");
        OAuthProof proof = OAuthProof.of(post(SOCIAL_ACCOUNTS + "/naver/authorize-url", session, "{\"currentPassword\":\"%s\"}".formatted(PASSWORD)));
        String code = "code-" + UUID.randomUUID();
        given(provider.authenticate(SocialProvider.NAVER, code, proof.state()))
            .willReturn(new SocialProfile(SocialProvider.NAVER, "naver-" + customer.id(), null, false, null));
        return () -> post(SOCIAL_ACCOUNTS + "/naver", session, proof.body(code, ""));
    }

    /** 메일로 받은 재설정 링크. 부르면 새 비밀번호를 저장한다. */
    private Callable<MvcTestResult> resetPassword() {
        String token = opaqueTokens.generate();
        passwordResets.save(opaqueTokens.fingerprint(token), CustomerPasswordResetGrant.of(customer), Duration.ofMinutes(10));
        return () -> post("/api/v1/auth/password-reset", null, "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, NEW_PASSWORD));
    }

    /** 이 컨테이너는 탈퇴 시험만 쓰고 차례로 돌므로, 기다리는 잠금은 겹치게 한 두 요청의 것이다. */
    private void awaitRowLockWait() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) == 0) {
            assertThat(System.nanoTime()).as("4초 안에 행 잠금을 기다리는 요청이 없다").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    private static <T> T call(Callable<T> callable) {
        try {
            return callable.call();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static <T> T join(Future<T> future) {
        return call(() -> future.get(10, TimeUnit.SECONDS));
    }

    /** 처음 온 스레드를 열릴 때까지 세워 둔다. 두 번째부터는 지나간다. */
    private static final class Gate {

        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch opened = new CountDownLatch(1);
        private final AtomicBoolean used = new AtomicBoolean();

        private void pass() throws InterruptedException {
            if (used.compareAndSet(false, true)) {
                reached.countDown();
                assertThat(opened.await(10, TimeUnit.SECONDS)).as("관문이 열리지 않았다").isTrue();
            }
        }

        private void awaitReached() {
            assertThat(call(() -> reached.await(10, TimeUnit.SECONDS))).as("관문에 온 요청이 없다").isTrue();
        }

        private void open() {
            opened.countDown();
        }
    }
}
