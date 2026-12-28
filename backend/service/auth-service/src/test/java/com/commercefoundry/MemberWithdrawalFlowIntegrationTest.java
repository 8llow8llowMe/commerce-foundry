package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.security.token.revocation.RevokedAccessTokenKeys;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.nimbusds.jwt.SignedJWT;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 탈퇴 실행을 HTTP 부터 PostgreSQL · Redis 까지 본다 (#884). 다른 요청과의 겹침은 {@link MemberWithdrawalConcurrencyIntegrationTest} 가 본다. */
@EnabledWithDockerOrOnCi
class MemberWithdrawalFlowIntegrationTest extends MemberWithdrawalIntegrationSupport {

    @Autowired
    private StringRedisTemplate redis;

    @Test
    @DisplayName("비밀번호 회원 — 익명화 · 배송지와 연결 삭제 · 이벤트 한 건 · 모든 기기 로그아웃이고, 같은 이메일 · 같은 소셜로 바로 다시 가입한다")
    void passwordCustomer() throws Exception {
        Member customer = registerPasswordCustomer();
        Session current = login(customer);
        Session otherDevice = login(customer);
        MvcTestResult preview = mvc.get().uri(WITHDRAWAL).header(HttpHeaders.AUTHORIZATION, "Bearer " + current.accessToken()).exchange();
        assertThat(preview).hasStatusOk();
        assertThat(preview).bodyJson().extractingPath("$.dataBody.enabled").isEqualTo(true);

        MvcTestResult result = withdrawWithPassword(current);

        assertThat(result).hasStatusOk();
        assertThat(result).headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
        Instant withdrawnAt = Instant.parse(field(result, "withdrawnAt"));
        assertWithdrawn(customer.id());
        assertThat(((Timestamp) memberRow(customer.id()).get("withdrawn_at")).toInstant()).isEqualTo(withdrawnAt);
        assertThat(rows("member_agreement", customer.id())).isEqualTo(1);
        assertThat(redis.hasKey(RevokedAccessTokenKeys.of(SignedJWT.parse(current.accessToken()).getJWTClaimsSet().getJWTID()).value())).isTrue();

        assertRejected(attemptLogin(customer.email()), HttpStatus.BAD_REQUEST, "AUTH_001");
        assertRejected(reissue(current.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertRejected(reissue(otherDevice.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertRejected(mvc.get().uri("/api/v1/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + otherDevice.accessToken()).exchange(),
            HttpStatus.NOT_FOUND, "AUTH_003");
        assertRejected(addAddress(otherDevice), HttpStatus.NOT_FOUND, "AUTH_003");
        assertRejected(withdrawWithPassword(current), HttpStatus.UNAUTHORIZED, "AUTH_011");

        assertThat(post("/api/v1/auth/sign-up", null, """
            {"email":"%s","password":"%s","name":"홍길동","agreements":{"termsOfService":true,"privacyPolicy":true,"marketing":false}}"""
            .formatted(customer.email(), PASSWORD))).hasStatus2xxSuccessful();
        assertThat(attemptLogin(customer.email())).hasStatusOk();
        Session rejoined = Session.of(socialLogin(subject(customer.id())));
        assertThat(SignedJWT.parse(rejoined.accessToken()).getJWTClaimsSet().getSubject()).isNotEqualTo(String.valueOf(customer.id()));
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("비밀번호가 비었거나 틀리면 AUTH_058 이고 아무것도 바뀌지 않는다. 주문도 보지 않는다")
    void wrongPassword() {
        Member customer = registerPasswordCustomer();
        Session session = login(customer);
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());

        assertRejected(withdrawWithRecentLogin(session), HttpStatus.BAD_REQUEST, "AUTH_058");
        assertRejected(post(WITHDRAWAL, session, "{\"currentPassword\":\"wrong-fixture-1\"}"), HttpStatus.BAD_REQUEST, "AUTH_058");

        assertUntouched(customer, session, before);
        verify(orders, never()).observe(anyLong());
    }

    @Test
    @DisplayName("진행 중 주문이 있으면 AUTH_072, 주문을 볼 수 없으면 AUTH_065 이고 아무것도 바뀌지 않는다")
    void blockedOrUnavailable() {
        Member customer = registerPasswordCustomer();
        Session session = login(customer);
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());

        given(orders.observe(customer.id())).willReturn(observation(ObservedOrderStatus.PAID));
        assertRejected(withdrawWithPassword(session), HttpStatus.CONFLICT, "AUTH_072");
        given(orders.observe(customer.id())).willThrow(new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));
        assertRejected(withdrawWithPassword(session), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_065");

        assertUntouched(customer, session, before);
    }

    @Test
    @DisplayName("소셜 전용 회원 — 방금 로그인했으면 탈퇴하고, 같은 소셜로 바로 새로 가입한다")
    void socialOnlyCustomer() throws Exception {
        String subject = "social-only-" + UUID.randomUUID();
        Session session = Session.of(socialLogin(subject));
        long memberId = memberId(session);

        assertThat(withdrawWithRecentLogin(session)).hasStatusOk();

        assertWithdrawn(memberId);
        assertRejected(reissue(session.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        assertThat(memberId(Session.of(socialLogin(subject)))).isNotEqualTo(memberId);
    }

    @Test
    @DisplayName("소셜 전용 회원 — 11분 전 로그인은 AUTH_073 이고 재발급해도 로그인 시각은 그대로다. 다시 로그인하면 탈퇴한다")
    void socialOnlyStaleLogin() throws Exception {
        String subject = "social-stale-" + UUID.randomUUID();
        clock.advance(Duration.ofMinutes(-11));
        Session stale = Session.of(socialLogin(subject));
        clock.reset();
        long memberId = memberId(stale);
        Map<String, List<Map<String, Object>>> before = everythingOf(memberId);

        assertRejected(withdrawWithRecentLogin(stale), HttpStatus.BAD_REQUEST, "AUTH_073");
        Session reissued = Session.of(reissue(stale.refreshToken()));
        assertRejected(withdrawWithRecentLogin(reissued), HttpStatus.BAD_REQUEST, "AUTH_073");
        assertRejected(post(WITHDRAWAL, reissued, "{\"currentPassword\":\"%s\"}".formatted(PASSWORD)), HttpStatus.BAD_REQUEST, "AUTH_073");

        assertThat(everythingOf(memberId)).isEqualTo(before);
        verify(orders, never()).observe(anyLong());
        assertThat(withdrawWithRecentLogin(Session.of(socialLogin(subject)))).hasStatusOk();
        assertWithdrawn(memberId);
    }

    @Test
    @DisplayName("폐기 도중 Redis 가 실패하면 AUTH_013 이고 회원 · 연결 · 배송지 · 이벤트가 그대로다. 로그인은 끊겼을 수 있고, 다시 로그인하면 탈퇴한다")
    void revocationFailure() {
        clock.advance(Duration.ofSeconds(-5));
        Member customer = registerPasswordCustomer();
        Session session = login(customer);
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            if (calls.incrementAndGet() == 2) {
                throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
            }
            return call.callRealMethod();
        }).when(refreshTokens).revokeMemberFamilies(eq(customer.id()), any(), any());

        assertRejected(withdrawWithPassword(session), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_013");

        assertThat(everythingOf(customer.id())).isEqualTo(before);
        assertRejected(reissue(session.refreshToken()), HttpStatus.UNAUTHORIZED, "AUTH_011");
        clock.reset();
        assertThat(withdrawWithPassword(login(customer))).hasStatusOk();
        assertWithdrawn(customer.id());
    }

    @Test
    @DisplayName("이메일 묘비값을 다른 회원이 쓰고 있으면 500 · COMMON_000 이고 아무것도 바뀌지 않는다")
    void tombstoneEmailTaken() {
        Member customer = registerPasswordCustomer();
        Session session = login(customer);
        // 신규 계정은 그 도메인을 받지 않는다. 이관 · 수동 SQL 로만 생기는 행이다
        jdbc.update("update auth.member set email = ? where id = ?", Member.withdrawnEmail(customer.id()), registerPasswordCustomer().id());
        Map<String, List<Map<String, Object>>> before = everythingOf(customer.id());

        assertRejected(withdrawWithPassword(session), HttpStatus.INTERNAL_SERVER_ERROR, "COMMON_000");

        assertUntouched(customer, session, before);
    }

    /** 서버가 커밋을 처리했는지 모르는 실패다. "다시 시도"(AUTH_074)로 답하면 이미 탈퇴한 회원에게 실패했다고 말할 수 있다. */
    @Test
    @DisplayName("커밋하는 순간 DB 연결이 끊기면 AUTH_074 가 아니라 500 · AUTH_075 다")
    void connectionLostWhileCommitting() {
        Member customer = registerPasswordCustomer();
        Session session = login(customer);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            if (calls.incrementAndGet() == 2) {
                terminate(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
            }
            return result;
        }).when(refreshTokens).revokeMemberFamilies(eq(customer.id()), any(), any());

        assertRejected(withdrawWithPassword(session), HttpStatus.INTERNAL_SERVER_ERROR, "AUTH_075");

        assertThat(memberRow(customer.id()).get("withdrawn_at")).isNull();
    }

    private static void terminate(int pid) throws Exception {
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("select pg_terminate_backend(" + pid + ", 3000)");
        }
    }

    private static long memberId(Session session) throws Exception {
        return Long.parseLong(SignedJWT.parse(session.accessToken()).getJWTClaimsSet().getSubject());
    }

    /** DB 가 그대로이고 로그인도 끊기지 않았다. */
    private void assertUntouched(Member customer, Session session, Map<String, List<Map<String, Object>>> before) {
        assertThat(everythingOf(customer.id())).isEqualTo(before);
        assertThat(refreshTokens.findMemberRevokedAt(customer.id())).isEmpty();
        assertThat(reissue(session.refreshToken())).hasStatusOk();
    }
}
