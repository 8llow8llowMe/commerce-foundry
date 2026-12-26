package com.commercefoundry.domainlayer.member.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.commercefoundry.domainlayer.member.adapter.out.event.MemberWithdrawnEventAdapter;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.mapper.MemberAgreementMapperImpl;
import com.commercefoundry.domainlayer.member.application.mapper.MemberMapperImpl;
import com.commercefoundry.domainlayer.member.application.port.out.MemberAgreementRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSessionRevocationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalProcessor;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.shippingaddress.adapter.out.persistence.ShippingAddressRepositoryAdapter;
import com.commercefoundry.domainlayer.shippingaddress.application.command.ShippingAddressCommand;
import com.commercefoundry.domainlayer.shippingaddress.application.exception.ShippingAddressErrorCode;
import com.commercefoundry.domainlayer.shippingaddress.application.exception.ShippingAddressException;
import com.commercefoundry.domainlayer.shippingaddress.application.mapper.ShippingAddressMapperImpl;
import com.commercefoundry.domainlayer.shippingaddress.application.service.processor.ShippingAddressProcessor;
import com.commercefoundry.domainlayer.shippingaddress.domain.model.ShippingAddress;
import com.commercefoundry.global.config.AuthServiceFeaturesConfig;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.properties.ShippingAddressProperties;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.issuer.JwtIssuer;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.AdjustableClock;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.InMemoryRefreshTokenStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 탈퇴(#884)의 쓰기를 PostgreSQL 에서 본다. Processor · outbox 저장소는 실제 빈이고 커밋까지 한다 — 폐기 뒤에 SQL 이 남는지는 커밋해야 보인다.
 * Redis 는 대역이다. 원격 조회 · 응답은 withdrawal Facade 의 시험이 본다.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=auth",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.member.adapter.out.persistence.MemberWithdrawalPersistenceTest$Timeline",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({
    AuthServiceFeaturesConfig.class,
    AuthTokenProcessor.class,
    JpaOutboxStore.class,
    MemberAgreementMapperImpl.class,
    MemberAgreementRepositoryAdapter.class,
    MemberMapperImpl.class,
    MemberRepositoryAdapter.class,
    MemberSessionRevocationProcessor.class,
    MemberWithdrawalProcessor.class,
    MemberWithdrawnEventAdapter.class,
    QuerydslConfigurer.class,
    ShippingAddressMapperImpl.class,
    ShippingAddressProcessor.class,
    ShippingAddressRepositoryAdapter.class,
    SocialIdentityRepositoryAdapter.class
})
class MemberWithdrawalPersistenceTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = MemberRepositoryPostgres.instance();

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz012345";
    private static final String EMAIL = "withdrawal-fixture@example.com";
    private static final long MEMBER_ID = 9_000_301L;
    /** 같은 표를 쓰는 다른 회원. 탈퇴가 건드리지 않아야 한다. */
    private static final long OTHER_MEMBER_ID = 9_000_302L;
    private static final ShippingAddressCommand ADDRESS =
        new ShippingAddressCommand("집", "홍길동", "010-1234-5678", "KR", "06236", "서울특별시 강남구 테헤란로 123", null, null, null);
    private static final ShippingAddressCommand CHANGED_ADDRESS =
        new ShippingAddressCommand("회사", "홍길동", "010-1234-5678", "KR", "04524", "서울특별시 중구 세종대로 110", null, null, null);

    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberRepositoryPort members;
    @Autowired MemberAgreementRepositoryPort agreements;
    @Autowired SocialIdentityRepositoryPort identities;
    @Autowired ShippingAddressProcessor addresses;
    @Autowired MemberWithdrawalProcessor withdrawals;
    @Autowired AuthTokenProcessor tokens;
    @Autowired InMemoryRefreshTokenStore store;
    @Autowired OpaqueTokenGenerator opaqueTokens;
    @Autowired AdjustableClock clock;

    private TransactionTemplate transaction;
    private Member customer;
    private long addressId;

    @BeforeAll
    @AfterAll
    static void verifyNoCommittedFixture(@Autowired JdbcTemplate jdbc) {
        assertThat(rows(jdbc, "member", "id") + rows(jdbc, "social_identity", "member_id") + rows(jdbc, "member_agreement", "member_id")
            + rows(jdbc, "shipping_address", "member_id")).as("공유 PostgreSQL 에 남은 탈퇴 픽스처").isZero();
        assertThat(outboxRows(jdbc)).isZero();
    }

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactions);
        clock.freezeAt(TestTokens.NOW);
        store.clear();
        store.unavailable = false;
        customer = transaction.execute(status -> register(MEMBER_ID, EMAIL));
        transaction.executeWithoutResult(status -> register(OTHER_MEMBER_ID, "withdrawal-other@example.com"));
        addressId = addresses.getAddresses(MEMBER_ID).addresses().getFirst().id();
        Timeline.ENTRIES.clear();
    }

    @AfterEach
    void cleanUp() {
        clock.reset();
        store.unavailable = false;
        transaction.executeWithoutResult(status -> {
            for (String table : List.of("social_identity", "member_agreement", "shipping_address")) {
                jdbc.update("delete from auth." + table + " where member_id in (?, ?)", MEMBER_ID, OTHER_MEMBER_ID);
            }
            jdbc.update("delete from auth.member where id in (?, ?)", MEMBER_ID, OTHER_MEMBER_ID);
            jdbc.update("delete from auth.outbox where aggregate_id in (?, ?)", String.valueOf(MEMBER_ID), String.valueOf(OTHER_MEMBER_ID));
        });
    }

    /** 회원 표에 칸이 늘면 여기서 깨진다 — 새 칸이 개인정보면 {@link Member#withdraw} 가 함께 지워야 한다. */
    @Test
    @DisplayName("회원 행은 이메일 · 해시 · 이름 · 전화가 자리값이 되고 탈퇴 시각이 남는다. 가입 시각 · 역할은 그대로고 버전이 하나 오른다")
    void memberRow() {
        Map<String, Object> before = memberRow(MEMBER_ID);
        Map<String, Object> other = memberRow(OTHER_MEMBER_ID);
        clock.advance(Duration.ofNanos(123_456_789));

        Instant withdrawnAt = withdraw(customer);

        assertThat(withdrawnAt).isEqualTo(TestTokens.NOW.plusNanos(123_456_000));
        Map<String, Object> after = memberRow(MEMBER_ID);
        assertThat(after).contains(
            entry("id", MEMBER_ID), entry("email", "withdrawn-9000301@withdrawn.invalid"), entry("password_hash", "!withdrawn"), entry("password_enabled", true),
            entry("name", "탈퇴한 회원"), entry("phone", null), entry("role", "CUSTOMER"), entry("deactivated_at", null),
            entry("withdrawn_at", Timestamp.from(withdrawnAt)), entry("version", customer.version() + 1), entry("created_at", before.get("created_at")));
        assertThat(after).containsOnlyKeys("id", "email", "password_hash", "password_enabled", "name", "phone", "role", "deactivated_at", "withdrawn_at", "version",
            "created_at", "updated_at");
        assertThat(memberRow(OTHER_MEMBER_ID)).isEqualTo(other);
    }

    @Test
    @DisplayName("소셜 연결 · 배송지는 0건, 동의 이력은 그대로다. 다른 회원 것은 남고, 같은 이메일 · 같은 소셜로 바로 다시 가입할 수 있다")
    void linkedRows() {
        withdraw(customer);

        assertThat(rows("social_identity", MEMBER_ID)).isZero();
        assertThat(rows("shipping_address", MEMBER_ID)).isZero();
        assertThat(rows("member_agreement", MEMBER_ID)).isEqualTo(2);
        assertThat(List.of(rows("social_identity", OTHER_MEMBER_ID), rows("shipping_address", OTHER_MEMBER_ID))).containsExactly(2L, 2L);

        assertThat(members.existsByEmail(EMAIL)).isFalse();
        assertThat(identities.findMemberId(SocialProvider.KAKAO, subject(MEMBER_ID))).isEmpty();
        transaction.executeWithoutResult(status -> {
            assertThat(members.save(Member.signUp(9_000_303L, EMAIL, HASH, "홍길동", null)).id()).isEqualTo(9_000_303L);
            identities.append(9_000_304L, 9_000_303L, SocialProvider.KAKAO, subject(MEMBER_ID));
            status.setRollbackOnly();
        });
    }

    @Test
    @DisplayName("탈퇴 이벤트 한 건이 회원 행과 같은 탈퇴 시각으로 outbox 에 남고, 봉투에 이메일 · 이름 · 전화가 없다")
    void outbox() {
        Instant withdrawnAt = withdraw(customer);

        List<Map<String, Object>> events = jdbc.queryForList("select * from auth.outbox where aggregate_id = ?", String.valueOf(MEMBER_ID));
        assertThat(events).hasSize(1);
        assertThat(events.getFirst()).contains(entry("aggregate_type", "member"), entry("event_type", "member-withdrawn"), entry("schema_version", 1),
            entry("published_at", null));
        assertThat((String) events.getFirst().get("payload")).contains("\"withdrawnAt\":\"" + withdrawnAt + "\"", "\"memberId\":\"" + MEMBER_ID + "\"")
            .doesNotContain("@", "홍길동", "0101234");
    }

    /** 폐기 뒤에 SQL 이 남으면 Redis 지연으로 시간 상한을 넘겨 폐기만 되고 탈퇴는 롤백될 수 있다. */
    @Test
    @DisplayName("outbox INSERT 는 연결 삭제 전에 나가고, 폐기 뒤에는 커밋까지 SQL 이 하나도 없다")
    void revocationIsLast() {
        withdraw(customer);

        assertThat(Timeline.ENTRIES).filteredOn(step -> !step.startsWith("select")).containsExactly(
            "delete from shipping_address", "update member", "insert into outbox", "delete from social_identity", Timeline.REVOKED, Timeline.REVOKED);
        assertThat(Timeline.ENTRIES).endsWith("delete from social_identity", Timeline.REVOKED, Timeline.REVOKED);
    }

    @Test
    @DisplayName("폐기하지 못하면 AUTH_013 이고 회원 · 연결 · 배송지 · outbox 가 모두 그대로다")
    void revocationFailureRollsBackEverything() {
        Map<String, Object> before = memberRow(MEMBER_ID);

        assertRejected(() -> transaction.execute(status -> {
            Member locked = withdrawals.lockForWithdrawal(customer, TestTokens.NOW);
            addresses.deleteAllOf(MEMBER_ID);
            store.unavailable = true;
            return withdrawals.withdraw(locked);
        }), MemberErrorCode.TOKEN_STORE_UNAVAILABLE);

        assertThat(Timeline.ENTRIES).as("쓰기까지 갔다가 롤백한 것이다").contains("update member", "insert into outbox", "delete from social_identity");
        assertUntouched(before);
    }

    /** 신규 계정은 예약 도메인을 받지 않아 이관 · 수동 SQL 로만 생긴다. */
    @Test
    @DisplayName("이메일 묘비값을 다른 행이 쓰고 있으면 이메일 중복이 아니라 IllegalStateException 이고 모두 그대로다")
    void tombstoneCollision() {
        jdbc.update("update auth.member set email = ? where id = ?", Member.withdrawnEmail(MEMBER_ID), OTHER_MEMBER_ID);
        Map<String, Object> before = memberRow(MEMBER_ID);

        assertThatThrownBy(() -> withdraw(customer)).isInstanceOf(IllegalStateException.class).cause()
            .isInstanceOfSatisfying(MemberException.class, cause -> assertThat(cause.getErrorCode()).isEqualTo(MemberErrorCode.DUPLICATE_EMAIL));

        assertUntouched(before);
        assertThat(store.findMemberRevokedAt(MEMBER_ID)).isEmpty();
    }

    @Test
    @DisplayName("트랜잭션 밖에서 부르면 거절한다 — 회원 행 잠금과 쓰기가 한 커밋이어야 한다")
    void requiresTransaction() {
        assertThatThrownBy(() -> withdrawals.lockForWithdrawal(customer, TestTokens.NOW)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> withdrawals.withdraw(customer)).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(Timeline.ENTRIES).isEmpty();
    }

    @Test
    @DisplayName("탈퇴 전에 받은 refresh 는 다른 기기 것까지 회전하지 못하고, 커밋 뒤 정리는 이 기기의 family 와 access jti 를 끊는다")
    void sessions() {
        String current = tokens.issueForLogin(customer, clock.instant()).refreshToken();
        String otherDevice = tokens.issueForLogin(customer, clock.instant()).refreshToken();
        String familyId = store.findSession(opaqueTokens.fingerprint(current)).orElseThrow().familyId();

        withdraw(customer);
        withdrawals.endCurrentSession(MEMBER_ID, "current-jti", current);

        assertThat(store.familyAlive(familyId)).isFalse();
        assertThat(store.accessTokenRevoked("current-jti")).isTrue();
        assertRejected(() -> tokens.reissue(tokens.findSession(otherDevice), customer), MemberErrorCode.REFRESH_TOKEN_INVALID);
    }

    @Test
    @DisplayName("겹친 탈퇴 둘은 하나만 성공하고, 기다린 쪽은 AUTH_003 이며 이벤트는 한 건이다")
    void concurrentWithdrawals() {
        AtomicReference<Future<Instant>> second = new AtomicReference<>();
        race(executor -> {
            transaction.executeWithoutResult(status -> {
                withdrawInTransaction(customer);
                second.set(waiting(executor, () -> withdraw(customer)));
            });
            assertRejected(() -> join(second.get()), MemberErrorCode.NOT_FOUND_MEMBER);
        });

        assertThat(outboxRows(jdbc)).isEqualTo(1);
    }

    /** 배송지 수정은 회원 행을 잠그지 않는다. */
    @Test
    @DisplayName("탈퇴와 겹친 배송지 수정은 지운 배송지를 되살리지 않는다 — 탈퇴가 먼저면 AUTH_022, 수정이 먼저면 탈퇴가 기다렸다 지운다")
    void addressUpdateDoesNotResurrect() {
        AtomicReference<Future<Object>> waiting = new AtomicReference<>();
        race(executor -> {
            transaction.executeWithoutResult(status -> {
                withdrawInTransaction(customer);
                waiting.set(waiting(executor, () -> transaction.execute(update -> addresses.update(MEMBER_ID, addressId, CHANGED_ADDRESS))));
            });
            assertThatThrownBy(() -> join(waiting.get())).isInstanceOfSatisfying(ShippingAddressException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(ShippingAddressErrorCode.SHIPPING_ADDRESS_UPDATE_CONFLICT));
        });
        assertThat(rows("shipping_address", MEMBER_ID)).isZero();

        Member other = members.findById(OTHER_MEMBER_ID).orElseThrow();
        ShippingAddress address = addresses.getAddresses(OTHER_MEMBER_ID).addresses().getFirst();
        race(executor -> {
            transaction.executeWithoutResult(status -> {
                addresses.update(OTHER_MEMBER_ID, address.id(), CHANGED_ADDRESS);
                waiting.set(waiting(executor, () -> withdraw(other)));
            });
            assertThat(join(waiting.get())).isEqualTo(TestTokens.NOW);
        });
        assertThat(rows("shipping_address", OTHER_MEMBER_ID)).isZero();
    }

    /** withdrawal Facade 가 부를 순서 그대로다. */
    private Instant withdraw(Member confirmed) {
        return transaction.execute(status -> withdrawInTransaction(confirmed));
    }

    private Instant withdrawInTransaction(Member confirmed) {
        Member locked = withdrawals.lockForWithdrawal(confirmed, TestTokens.NOW);
        addresses.deleteAllOf(locked.id());
        return withdrawals.withdraw(locked);
    }

    /** 전화 · 연결 둘 · 배송지 둘 · 동의 이력 둘을 가진 일반 회원. */
    private Member register(long memberId, String email) {
        Member saved = members.save(Member.signUp(memberId, email, HASH, "홍길동", "010-1234-5678"));
        identities.append(memberId * 10 + 1, memberId, SocialProvider.KAKAO, subject(memberId));
        identities.append(memberId * 10 + 2, memberId, SocialProvider.NAVER, subject(memberId));
        agreements.appendAll(List.of(
            new MemberAgreement(memberId * 10 + 3, memberId, AgreementType.TERMS_OF_SERVICE, true, "tos-test"),
            new MemberAgreement(memberId * 10 + 4, memberId, AgreementType.MARKETING, true, "marketing-test")));
        addresses.create(memberId, ADDRESS, true);
        addresses.create(memberId, ADDRESS, false);
        return saved;
    }

    private static String subject(long memberId) {
        return "withdrawal-subject-" + memberId;
    }

    private void assertUntouched(Map<String, Object> before) {
        assertThat(memberRow(MEMBER_ID)).isEqualTo(before);
        assertThat(List.of(rows("social_identity", MEMBER_ID), rows("shipping_address", MEMBER_ID), rows("member_agreement", MEMBER_ID))).containsExactly(2L, 2L, 2L);
        assertThat(outboxRows(jdbc)).isZero();
    }

    private Map<String, Object> memberRow(long memberId) {
        return jdbc.queryForMap("select * from auth.member where id = ?", memberId);
    }

    private long rows(String table, long memberId) {
        return jdbc.queryForObject("select count(*) from auth." + table + " where member_id = ?", Long.class, memberId);
    }

    private static long rows(JdbcTemplate jdbc, String table, String column) {
        return jdbc.queryForObject("select count(*) from auth." + table + " where " + column + " in (?, ?)", Long.class, MEMBER_ID, OTHER_MEMBER_ID);
    }

    private static long outboxRows(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select count(*) from auth.outbox where aggregate_id in (?, ?)", Long.class, String.valueOf(MEMBER_ID), String.valueOf(OTHER_MEMBER_ID));
    }

    private interface Race {

        void run(ExecutorService executor) throws Exception;
    }

    private static void race(Race race) {
        try (var executor = Executors.newSingleThreadExecutor()) {
            race.run(executor);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /** 다른 스레드에서 돌려 행 잠금을 기다리게 된 뒤에 돌려준다. {@code pg_locks} 는 트랜잭션 안에서도 지금 상태를 돌려준다. */
    private <T> Future<T> waiting(ExecutorService executor, Callable<? extends T> call) {
        Future<T> future = executor.submit(call::call);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) == 0) {
            assertThat(System.nanoTime()).as("3초 안에 잠금을 기다리는 트랜잭션이 없다").isLessThan(deadline);
            Thread.onSpinWait();
        }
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

    /** Hibernate 가 보낸 SQL("동사 표")과 Redis 폐기를 한 줄에 순서대로 적는다. Hibernate 가 클래스 이름으로 만든다. */
    public static final class Timeline implements StatementInspector {

        static final String REVOKED = "redis: revoke member families";
        static final List<String> ENTRIES = new CopyOnWriteArrayList<>();
        private static final Pattern STATEMENT = Pattern.compile("^(select|insert into|update|delete from)\\b.*?\\bauth\\.(\\w+)", Pattern.DOTALL);

        @Override
        public String inspect(String sql) {
            Matcher matcher = STATEMENT.matcher(sql);
            ENTRIES.add(matcher.find() ? matcher.group(1) + " " + matcher.group(2) : sql);
            return sql;
        }
    }

    @TestConfiguration
    static class Beans {

        @Bean
        AdjustableClock clock() {
            return new AdjustableClock();
        }

        @Bean
        InMemoryRefreshTokenStore refreshTokenStore() {
            return new InMemoryRefreshTokenStore() {
                @Override
                public synchronized void revokeMemberFamilies(long memberId, Instant revokedAt, Duration ttl) {
                    Timeline.ENTRIES.add(Timeline.REVOKED);
                    super.revokeMemberFamilies(memberId, revokedAt, ttl);
                }
            };
        }

        @Bean
        RefreshTokenRotationPolicy refreshTokenRotationPolicy() {
            return new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));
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
        ShippingAddressProperties shippingAddressProperties() {
            return new ShippingAddressProperties(3);
        }

        @Bean
        EventPublisher eventPublisher(JpaOutboxStore outboxStore, AdjustableClock clock) {
            return new EventPublisher(() -> outboxStore, new EventEnvelopeCodec(65_536), "auth", clock);
        }
    }
}
