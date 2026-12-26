package com.commercefoundry.domainlayer.member.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.AuthTokenResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.AuthWebPresenter;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.SocialWebPresenter;
import com.commercefoundry.domainlayer.member.application.command.SignUpCommand;
import com.commercefoundry.domainlayer.member.application.command.SocialLoginCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import com.commercefoundry.domainlayer.member.application.mapper.MemberAgreementMapperImpl;
import com.commercefoundry.domainlayer.member.application.mapper.MemberMapperImpl;
import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberAgreementRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.SocialAuthWebFacade;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.CustomerPasswordResetAccountProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSessionRevocationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSignUpProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SocialAccountProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SocialAuthorizationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SocialMemberProcessor;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.SignUpAgreements;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.global.config.AuthServiceFeaturesConfig;
import com.commercefoundry.global.properties.AgreementProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.issuer.JwtIssuer;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.AdjustableClock;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.InMemoryRefreshTokenStore;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 소셜 전용 계정 구분, 재설정의 연결 해제(#1894)와 고객이 직접 하는 연결 해제(#1895)를 PostgreSQL 에서 본다. Processor 는 실제 빈이라 선언한 트랜잭션이 그대로 걸린다.
 * 겹치는 순서는 잠들지 않고 {@code pg_locks} 의 대기로 고정한다.
 */
@DataJpaTest
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=auth",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({
    AuthServiceFeaturesConfig.class,
    AuthTokenProcessor.class,
    AuthWebPresenter.class,
    CustomerPasswordResetAccountProcessor.class,
    MemberAgreementMapperImpl.class,
    MemberAgreementRepositoryAdapter.class,
    MemberMapperImpl.class,
    MemberRepositoryAdapter.class,
    MemberSessionRevocationProcessor.class,
    MemberSignUpProcessor.class,
    QuerydslConfigurer.class,
    SocialAccountProcessor.class,
    SocialAuthWebFacade.class,
    SocialIdentityRepositoryAdapter.class,
    SocialMemberProcessor.class,
    SocialWebPresenter.class
})
class SocialOnlyAccountPersistenceTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = MemberRepositoryPostgres.instance();

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz012345";
    private static final String NEXT_HASH = "$2a$10$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz543210";
    private static final long RACE_MEMBER_ID = 9_000_101L;
    private static final long RACE_IDENTITY_ID = 9_000_102L;
    private static final SocialProfile RACE_PROFILE =
        new SocialProfile(SocialProvider.KAKAO, "password-reset-race-subject", "password-reset-race@example.com", true, "홍길동");
    private static final SignUpAgreements AGREEMENTS = new SignUpAgreements(true, true, false);

    @Autowired PlatformTransactionManager transactions;
    @Autowired TestEntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberRepositoryPort members;
    @Autowired MemberAgreementRepositoryPort agreements;
    @Autowired SocialIdentityRepositoryPort identities;
    @Autowired CustomerPasswordResetAccountProcessor resets;
    @Autowired SocialMemberProcessor socialMembers;
    @Autowired SocialAccountProcessor socialAccounts;
    @Autowired MemberSignUpProcessor signUps;
    @Autowired MemberSessionRevocationProcessor revocation;
    @Autowired AuthTokenProcessor tokens;
    @Autowired SocialAuthWebFacade socialLogin;
    @Autowired InMemoryRefreshTokenStore store;
    @Autowired AdjustableClock clock;
    @Autowired SnowflakeIdGenerator ids;
    @MockitoBean SocialAuthorizationProcessor authorization;
    @MockitoBean MarketingConsentEventPort marketingConsentEvents;

    @BeforeAll
    @AfterAll
    static void verifyNoCommittedRaceFixture(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select (select count(*) from auth.member where id = ?) + (select count(*) from auth.social_identity where member_id = ?)",
            Long.class, RACE_MEMBER_ID, RACE_MEMBER_ID)).as("공유 PostgreSQL 에 남은 재설정 · 소셜 로그인 경합 픽스처").isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("재설정이 커밋되기 전에 시작한 소셜 로그인은 회원을 찾고도 커밋을 기다렸다가 AUTH_057 로 끝나고 세션을 만들지 않는다")
    void socialLoginDuringResetGetsNoSession() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<AuthTokenResponse>> login = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH).socialAccountsUnlinked()).isTrue();
                login.set(loginStartedAfterRevocation(executor));
            });

            assertThatThrownBy(() -> login.get().get(5, TimeUnit.SECONDS)).cause().isInstanceOfSatisfying(MemberException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT));
            assertThat(store.familyCount()).isZero();
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("재설정이 롤백되면 기다리던 소셜 로그인은 통과하고, 비밀번호와 연결은 그대로다")
    void socialLoginPassesWhenResetRollsBack() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<AuthTokenResponse>> login = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH);
                login.set(loginStartedAfterRevocation(executor));
                status.setRollbackOnly();
            });

            String refresh = login.get().get(5, TimeUnit.SECONDS).refreshToken();
            assertThat(tokens.reissue(tokens.findSession(refresh), customer)).isNotNull();
            assertThat(members.findById(customer.id())).contains(customer);
            assertThat(identities.findProviders(customer.id())).containsExactly(SocialProvider.KAKAO);
        });
    }

    /** 재설정이 기다리는 동안 시계를 옮긴다. 폐기 시각을 잠금 전에 재면 이 로그인보다 앞서 세션이 살아남는다. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결 재확인이 먼저 끝난 소셜 로그인은 토큰을 받아도 뒤이은 재설정의 폐기 시각에 걸린다 — 같은 시각에 시작했어도")
    void resetAfterRevalidationRevokesThatLogin() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<CustomerPasswordResetInfo>> reset = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(socialMembers.revalidate(customer.id(), RACE_PROFILE)).isEqualTo(customer);
                reset.set(executor.submit(() -> resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH)));
                awaitLockWaiter();
                assertThat(reset.get().isDone()).isFalse();
                clock.advance(Duration.ofSeconds(1));
            });
            assertThat(reset.get().get(5, TimeUnit.SECONDS).socialAccountsUnlinked()).isTrue();

            Instant revokedAt = clock.instant();
            for (Instant loginStartedAt : List.of(revokedAt, revokedAt.minusSeconds(1))) {
                String refresh = tokens.issueForLogin(customer, loginStartedAt).refreshToken();
                assertRevoked(() -> tokens.reissue(tokens.findSession(refresh), customer));
                assertRevoked(() -> revocation.requireIssuedAfterRevocation(customer.id(), loginStartedAt));
            }
        });
    }

    /** 재설정이 잠금 전에 읽은 연결만 지우면 기다리는 동안 커밋된 연결이 남는다. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("소셜 연결이 먼저 회원을 잠갔으면 기다리던 재설정이 방금 커밋된 연결까지 지운다")
    void resetWaitingForLinkRemovesTheNewLink() {
        var naver = new SocialProfile(SocialProvider.NAVER, "password-reset-link-race-subject", RACE_PROFILE.email(), true, "홍길동");
        race((executor, transaction, customer) -> {
            AtomicReference<Future<CustomerPasswordResetInfo>> reset = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(socialAccounts.link(customer.id(), clock.instant(), naver).providers())
                    .containsExactlyInAnyOrder(SocialProvider.KAKAO, SocialProvider.NAVER);
                reset.set(executor.submit(() -> resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH)));
                awaitLockWaiter();
                assertThat(reset.get().isDone()).isFalse();
            });

            assertThat(reset.get().get(5, TimeUnit.SECONDS).socialAccountsUnlinked()).isTrue();
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결 해제가 커밋되기 전에 시작한 소셜 로그인은 커밋을 기다렸다가 AUTH_057 로 끝나고 세션을 만들지 않는다 (#1895)")
    void socialLoginDuringDisconnectionGetsNoSession() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<AuthTokenResponse>> login = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(disconnect(customer, SocialProvider.KAKAO).sessionsRevoked()).isTrue();
                login.set(loginStartedAfterRevocation(executor));
            });

            assertRejected(() -> join(login.get()), MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
            assertThat(store.familyCount()).isZero();
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결 해제가 롤백되면 기다리던 소셜 로그인은 통과하고 연결은 그대로다 (#1895)")
    void socialLoginPassesWhenDisconnectionRollsBack() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<AuthTokenResponse>> login = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                disconnect(customer, SocialProvider.KAKAO);
                login.set(loginStartedAfterRevocation(executor));
                status.setRollbackOnly();
            });

            String refresh = join(login.get()).refreshToken();
            assertThat(tokens.reissue(tokens.findSession(refresh), customer)).isNotNull();
            assertThat(identities.findProviders(customer.id())).containsExactly(SocialProvider.KAKAO);
        });
    }

    /** {@link #resetAfterRevalidationRevokesThatLogin} 과 같이 기다리는 동안 시계를 옮긴다. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결 재확인이 먼저 끝난 소셜 로그인은 토큰을 받아도 뒤이은 연결 해제의 폐기 시각에 걸린다 — 같은 시각에 시작했어도 (#1895)")
    void disconnectionAfterRevalidationRevokesThatLogin() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<SocialAccountDisconnectionInfo>> disconnection = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(socialMembers.revalidate(customer.id(), RACE_PROFILE)).isEqualTo(customer);
                disconnection.set(waiting(executor, () -> disconnect(customer, SocialProvider.KAKAO)));
                clock.advance(Duration.ofSeconds(1));
            });
            assertThat(join(disconnection.get()).sessionsRevoked()).isTrue();

            Instant revokedAt = clock.instant();
            for (Instant loginStartedAt : List.of(revokedAt, revokedAt.minusSeconds(1))) {
                String refresh = tokens.issueForLogin(customer, loginStartedAt).refreshToken();
                assertRevoked(() -> tokens.reissue(tokens.findSession(refresh), customer));
            }
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결 해제를 기다린 같은 제공자의 다른 연결은 폐기 전 access 면 AUTH_011 로 남지 않고, 폐기 뒤 access 면 하나만 남는다 (#1895)")
    void linkWaitingForDisconnection() {
        var another = new SocialProfile(SocialProvider.KAKAO, "disconnection-link-race-subject", RACE_PROFILE.email(), true, "홍길동");
        for (boolean accessAfterRevocation : new boolean[]{false, true}) {
            race((executor, transaction, customer) -> {
                Instant issuedAt = accessAfterRevocation ? clock.instant().plusSeconds(1) : clock.instant();
                AtomicReference<Future<SocialAccountsInfo>> link = new AtomicReference<>();
                transaction.executeWithoutResult(status -> {
                    disconnect(customer, SocialProvider.KAKAO);
                    link.set(waiting(executor, () -> socialAccounts.link(customer.id(), issuedAt, another)));
                });

                if (accessAfterRevocation) {
                    assertThat(join(link.get()).providers()).containsExactly(SocialProvider.KAKAO);
                    assertThat(identities.findSubject(customer.id(), SocialProvider.KAKAO)).contains(another.subject());
                } else {
                    assertRejected(() -> join(link.get()), MemberErrorCode.REFRESH_TOKEN_INVALID);
                }
                assertThat(jdbc.queryForObject("select count(*) from auth.social_identity where member_id = ?", Long.class, customer.id()))
                    .isEqualTo(accessAfterRevocation ? 1 : 0);
            });
        }
    }

    /** 해제가 잠금 전에 읽은 상태로 판단하면 "연결돼 있지 않다" 로 끝나고 방금 커밋된 연결이 남는다. */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("소셜 연결이 먼저 회원을 잠갔으면 기다리던 해제가 방금 커밋된 연결까지 지운다 (#1895)")
    void disconnectionWaitingForLinkRemovesTheNewLink() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<SocialAccountDisconnectionInfo>> disconnection = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                linkNaver(customer);
                disconnection.set(waiting(executor, () -> disconnect(customer, SocialProvider.NAVER)));
            });

            assertThat(join(disconnection.get()))
                .isEqualTo(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, List.of(SocialProvider.KAKAO)), true));
            assertThat(identities.findProviders(customer.id())).containsExactly(SocialProvider.KAKAO);
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("재설정이 먼저면 기다리던 해제는 AUTH_011 이고, 해제가 먼저면 기다리던 재설정이 성공해 남은 연결까지 지운다 (#1895)")
    void disconnectionAndResetDoNotUndoEachOther() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<SocialAccountDisconnectionInfo>> disconnection = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH);
                disconnection.set(waiting(executor, () -> disconnect(customer, SocialProvider.KAKAO)));
            });
            assertRejected(() -> join(disconnection.get()), MemberErrorCode.REFRESH_TOKEN_INVALID);
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
        race((executor, transaction, customer) -> {
            linkNaver(customer);
            AtomicReference<Future<CustomerPasswordResetInfo>> reset = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(disconnect(customer, SocialProvider.KAKAO).accounts().providers()).containsExactly(SocialProvider.NAVER);
                reset.set(waiting(executor, () -> resets.reset(CustomerPasswordResetGrant.of(customer), NEXT_HASH)));
            });
            assertThat(join(reset.get()).socialAccountsUnlinked()).isTrue();
            assertThat(identities.findProviders(customer.id())).isEmpty();
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("같은 access 로 겹친 해제 둘은 하나만 성공하고 다른 하나는 AUTH_011 이다 (#1895)")
    void onlyOneOfTwoDisconnectionsSucceeds() {
        race((executor, transaction, customer) -> {
            AtomicReference<Future<SocialAccountDisconnectionInfo>> second = new AtomicReference<>();
            transaction.executeWithoutResult(status -> {
                assertThat(disconnect(customer, SocialProvider.KAKAO).sessionsRevoked()).isTrue();
                second.set(waiting(executor, () -> disconnect(customer, SocialProvider.KAKAO)));
            });
            assertRejected(() -> join(second.get()), MemberErrorCode.REFRESH_TOKEN_INVALID);
        });
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("연결돼 있지 않은 제공자의 해제는 폐기 시각을 남기지 않아 기존 refresh 를 그대로 회전할 수 있다 (#1895)")
    void disconnectingUnlinkedProviderKeepsSessions() {
        race((executor, transaction, customer) -> {
            String refresh = tokens.issueForLogin(customer, clock.instant()).refreshToken();

            assertThat(disconnect(customer, SocialProvider.NAVER))
                .isEqualTo(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, List.of(SocialProvider.KAKAO)), false));

            assertThat(store.findMemberRevokedAt(customer.id())).isEmpty();
            assertThat(tokens.reissue(tokens.findSession(refresh), customer)).isNotNull();
        });
    }

    /** 컨테이너를 나눠 쓰는 다른 시험이 바뀐 표를 보지 않게, 롤백되는 시험 트랜잭션 안에서만 돌린다. */
    @Test
    @DisplayName("#1894 DDL 은 칸이 없던 표에 다시 실행해도 성공하고, 이름만 같은 잘못된 제약을 바로잡는다")
    void passwordEnabledDdlCanBeRerun() throws Exception {
        String ddl = new ClassPathResource("ddl/1894-password-enabled-ddl.sql").getContentAsString(StandardCharsets.UTF_8);
        insertWithoutColumn(9_000_203L, MemberRole.STAFF);
        jdbc.execute("set local lock_timeout = '3s'");
        var expected = passwordEnabledSchema();
        jdbc.execute("alter table auth.member drop column password_enabled");

        jdbc.execute(ddl);
        jdbc.execute(ddl);
        jdbc.execute("alter table auth.member drop constraint ck_member_password_disabled_customer");
        jdbc.execute("alter table auth.member add constraint ck_member_password_disabled_customer check (true)");
        jdbc.execute(ddl);

        assertThat(jdbc.queryForObject("select password_enabled from auth.member where id = 9000203", Boolean.class)).isTrue();
        assertThat(passwordEnabledSchema()).isEqualTo(expected);
        assertThatThrownBy(() -> jdbc.update("update auth.member set password_enabled = false where id = 9000203"))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_member_password_disabled_customer");
    }

    /** 스키마 스냅숏(엔티티)과 운영 DDL 이 만든 칸 · 설명 · 제약을 견준다. */
    private Map<String, Object> passwordEnabledSchema() {
        return jdbc.queryForMap("""
            select c.column_default, c.is_nullable, c.data_type, pg_get_constraintdef(k.oid) as ck_definition,
                   col_description('auth.member'::regclass, c.ordinal_position::int) as description
            from information_schema.columns c
            join pg_constraint k on k.conrelid = 'auth.member'::regclass and k.conname = 'ck_member_password_disabled_customer'
            where c.table_schema = 'auth' and c.table_name = 'member' and c.column_name = 'password_enabled'
            """);
    }

    @Test
    @DisplayName("password_enabled 를 모르는 옛 버전의 INSERT 는 true 로 들어가고, 운영자 행의 false 는 제약이 거절한다")
    void defaultsToPasswordAndRejectsPasswordlessOperator() {
        insertWithoutColumn(9_000_201L, MemberRole.CUSTOMER);
        insertWithoutColumn(9_000_202L, MemberRole.STAFF);
        assertThat(jdbc.queryForList("select password_enabled from auth.member where id in (9000201, 9000202)", Boolean.class)).containsExactly(true, true);

        assertThat(jdbc.update("update auth.member set password_enabled = false where id = 9000201")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("update auth.member set password_enabled = false where id = 9000202"))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_member_password_disabled_customer");
    }

    /** 가입 · 연결은 실제 Processor 로 만든다 — 백필 기준이 기대는 저장 순서(회원 → 연결 → 약관)가 바뀌면 여기서 깨진다. */
    @Test
    @DisplayName("백필은 소셜로 처음 가입한 고객만 가려내고, 이메일 가입 뒤 연결 · 약관 이력이 없던 회원은 그대로 둔다. 버전을 올리고 두 번 돌려도 같다")
    void backfillMarksOnlySocialSignUps() throws Exception {
        Member social = socialMembers.register(profile("backfill-social"), AGREEMENTS, HASH);
        Member socialConsentChanged = socialMembers.register(profile("backfill-social-consent"), AGREEMENTS, HASH);
        appendAgreement(socialConsentChanged.id());
        long emailOnly = signUp("backfill-email-only");
        long emailLinked = signUp("backfill-email-linked");
        link(emailLinked);
        appendAgreement(emailLinked);
        long withoutAgreement = customerWithoutAgreement("backfill-no-agreement");
        link(withoutAgreement);
        long agreementAfterLink = customerWithoutAgreement("backfill-agreement-after-link");
        jdbc.update("update auth.member set created_at = created_at - interval '1 day' where id = ?", agreementAfterLink);
        link(agreementAfterLink);
        appendAgreement(agreementAfterLink);
        entityManager.flush();
        // 옛 버전이 만든 행처럼 되돌린다
        jdbc.update("update auth.member set password_enabled = true where id in (?, ?)", social.id(), socialConsentChanged.id());
        String backfill = new ClassPathResource("ddl/1894-password-enabled-backfill.sql").getContentAsString(StandardCharsets.UTF_8);

        assertThat(jdbc.update(backfill)).isEqualTo(2);
        assertThat(jdbc.update(backfill)).isZero();

        entityManager.clear();
        for (Member member : List.of(social, socialConsentChanged)) {
            assertThat(members.findById(member.id())).hasValueSatisfying(found -> {
                assertThat(found.isSocialOnly()).isTrue();
                assertThat(found.version()).isEqualTo(member.version() + 1);
            });
        }
        for (long id : List.of(emailOnly, emailLinked, withoutAgreement, agreementAfterLink)) {
            assertThat(members.findById(id)).hasValueSatisfying(found -> {
                assertThat(found.passwordEnabled()).isTrue();
                assertThat(found.version()).isZero();
            });
        }
    }

    private interface Race {

        void run(ExecutorService executor, TransactionTemplate transaction, Member customer) throws Exception;
    }

    /** 커밋된 일반 회원 + 카카오 연결 하나로 겹침을 돌리고, 끝나면 그 행만 지운다. */
    private void race(Race race) {
        var transaction = new TransactionTemplate(transactions);
        clock.freezeAt(TestTokens.NOW);
        store.clear();
        given(authorization.authenticate(any(), any(), any(), any())).willReturn(RACE_PROFILE);
        try (var executor = Executors.newSingleThreadExecutor()) {
            Member customer = transaction.execute(status -> {
                Member saved = members.save(Member.signUp(RACE_MEMBER_ID, RACE_PROFILE.email(), HASH, "홍길동", null));
                identities.append(RACE_IDENTITY_ID, saved.id(), RACE_PROFILE.provider(), RACE_PROFILE.subject());
                return saved;
            });
            race.run(executor, transaction, customer);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        } finally {
            clock.reset();
            transaction.executeWithoutResult(status -> {
                jdbc.update("delete from auth.social_identity where member_id = ?", RACE_MEMBER_ID);
                jdbc.update("delete from auth.member where id = ?", RACE_MEMBER_ID);
            });
        }
    }

    /**
     * 폐기 시각보다 늦게 시작한 로그인을 다른 스레드에서 돌리고, 잠금을 기다리게 된 뒤에 돌려준다. 시각으로는 끊기지 않으므로 연결 재확인만이 막는다.
     * 대조군 — 재설정이 커밋되기 전의 조회는 아직 회원을 돌려준다.
     */
    private Future<AuthTokenResponse> loginStartedAfterRevocation(ExecutorService executor) {
        clock.advance(Duration.ofSeconds(1));
        try {
            assertThat(executor.submit(() -> socialMembers.find(RACE_PROFILE)).get(5, TimeUnit.SECONDS)).map(Member::id).contains(RACE_MEMBER_ID);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
        Future<AuthTokenResponse> login = executor.submit(() -> socialLogin.login("kakao", new SocialLoginCommand("code", "state", "verifier", null)));
        awaitLockWaiter();
        assertThat(login.isDone()).isFalse();
        return login;
    }

    /** pg_locks 는 트랜잭션 안에서도 지금 상태를 돌려준다. */
    private void awaitLockWaiter() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) == 0) {
            assertThat(System.nanoTime()).as("3초 안에 잠금을 기다리는 트랜잭션이 없다").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    /** 겹침을 시작한 시각에 받은 access 로 해제한다. 재인증은 {@code customer} 를 읽은 때 끝난 것으로 본다. */
    private SocialAccountDisconnectionInfo disconnect(Member customer, SocialProvider provider) {
        return socialAccounts.disconnect(customer, TestTokens.NOW, provider);
    }

    private void linkNaver(Member customer) {
        socialAccounts.link(customer.id(), clock.instant(), new SocialProfile(SocialProvider.NAVER, "disconnection-race-naver-subject", null, false, null));
    }

    /** 다른 스레드에서 돌려 회원 행 잠금을 기다리게 된 뒤에 돌려준다. */
    private <T> Future<T> waiting(ExecutorService executor, Callable<T> call) {
        Future<T> future = executor.submit(call);
        awaitLockWaiter();
        assertThat(future.isDone()).isFalse();
        return future;
    }

    private static <T> T join(Future<T> future) throws Exception {
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException failed) {
            throw failed.getCause() instanceof Exception cause ? cause : failed;
        }
    }

    private static void assertRejected(ThrowingCallable call, MemberErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MemberException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }

    private static void assertRevoked(ThrowingCallable call) {
        assertRejected(call, MemberErrorCode.REFRESH_TOKEN_INVALID);
    }

    private void insertWithoutColumn(long id, MemberRole role) {
        jdbc.update("""
            insert into auth.member (id, email, password_hash, name, role, version, created_at, updated_at) values (?, ?, ?, '홍길동', ?, 0, now(), now())
            """, id, "without-column-" + id + "@example.com", HASH, role.name());
    }

    private static SocialProfile profile(String subject) {
        return new SocialProfile(SocialProvider.KAKAO, subject, subject + "@example.com", true, "홍길동");
    }

    private long signUp(String name) {
        return signUps.register(new SignUpCommand(name + "@example.com", "raw-password-1", "홍길동", null, AGREEMENTS), HASH).memberId();
    }

    private long customerWithoutAgreement(String name) {
        long id = members.save(Member.signUp(ids.generateId(), name + "@example.com", HASH, "홍길동", null)).id();
        entityManager.flush();
        return id;
    }

    private void link(long memberId) {
        socialAccounts.link(memberId, Instant.now(), profile("backfill-link-" + memberId));
    }

    private void appendAgreement(long memberId) {
        agreements.appendAll(List.of(new MemberAgreement(ids.generateId(), memberId, AgreementType.MARKETING, true, "marketing-test")));
    }

    @TestConfiguration
    static class Beans {

        private static final RefreshTokenRotationPolicy POLICY =
            new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));

        @Bean
        AdjustableClock clock() {
            return new AdjustableClock();
        }

        @Bean
        InMemoryRefreshTokenStore refreshTokenStore() {
            return new InMemoryRefreshTokenStore();
        }

        @Bean
        RefreshTokenRotationPolicy refreshTokenRotationPolicy() {
            return POLICY;
        }

        @Bean
        OpaqueTokenGenerator opaqueTokenGenerator() {
            return new OpaqueTokenGenerator();
        }

        @Bean
        JwtIssuer jwtIssuer() {
            return TestTokens.issuer(TestTokens.NOW);
        }

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(0, 0);
        }

        @Bean
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder(4);
        }

        @Bean
        AgreementProperties agreementProperties() {
            return new AgreementProperties(new AgreementProperties.Versions("tos-test", "privacy-test", "marketing-test"));
        }
    }
}
